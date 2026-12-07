package com.ses.migrator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * RDS の master の接続で読む、利用者と schema の状態（読取りだけ）。password の hash は読まない（前の password が残っているかは、有無だけを読む）。
 */
final class AccountState {

    /** RDS と MySQL の内部の利用者と role。 */
    private static final String INTERNAL = "'rdsadmin', 'rdsrepladmin', 'rdsproxyadmin', 'rds_superuser_role', 'mysql.sys', 'mysql.session', "
            + "'mysql.infoschema'";
    /** DB 全体の管理ができる権限（root 相当）。 */
    private static final String POWERFUL = "'SYSTEM_USER', 'ROLE_ADMIN', 'SET_ANY_DEFINER', 'SET_USER_ID', 'CONNECTION_ADMIN', "
            + "'SYSTEM_VARIABLES_ADMIN', 'APPLICATION_PASSWORD_ADMIN', 'BINLOG_ADMIN', 'ENCRYPTION_KEY_ADMIN', 'REPLICATION_APPLIER', "
            + "'REPLICATION_SLAVE_ADMIN', 'GROUP_REPLICATION_ADMIN', 'CLONE_ADMIN', 'XA_RECOVER_ADMIN', 'SESSION_VARIABLES_ADMIN', "
            + "'PERSIST_RO_VARIABLES_ADMIN'";
    private static final int MAX_NAMES = 10;
    /**
     * schema を書き換えられる権限（{@code mysql.user}・{@code mysql.db} の列）。schema の単位の TRIGGER と EVENT は、backup 用の利用者（dump）が持つので
     * 含めない: どちらも、作った本人の権限でしか動かず、本人に下の権限が無ければ書き換えられない。
     */
    private static final List<String> WRITE_COLUMNS = List.of("Insert_priv", "Update_priv", "Delete_priv", "Create_priv", "Drop_priv", "Alter_priv",
            "Index_priv", "References_priv", "Create_view_priv", "Create_routine_priv", "Alter_routine_priv", "Execute_priv");
    /** schema の単位で見る列（権限を渡せる {@code Grant_priv} も、表の単位と同じく数える）。 */
    private static final List<String> SCHEMA_COLUMNS = java.util.stream.Stream.concat(WRITE_COLUMNS.stream(), java.util.stream.Stream.of("Grant_priv"))
            .toList();
    /** 表・列・routine の単位で、書き換えられる権限。 */
    private static final Set<String> WRITE_PRIVILEGES = Set.of("Insert", "Update", "Delete", "Create", "Drop", "Grant", "References", "Index", "Alter",
            "Create View", "Trigger", "Execute", "Alter Routine");
    /**
     * 正当な、表の単位の書込みの権限（これだけを持つ利用者は、名前を記録する。1つでも越えれば不合格）。業務の DB: backup の書込み静止の要求
     * （{@code ops/backup/README.md} の権限の表）。保全の記録の DB: app の追記用の利用者（Journal の設計の GRANT）。
     */
    static final Map<DatabaseKind, Map<String, Set<String>>> TABLE_WRITES = Map.of(
            DatabaseKind.APPLICATION, Map.of("sys_backup_quiesce_request", Set.of("Insert", "Update")),
            DatabaseKind.JOURNAL, Map.of("pj_head", Set.of("Insert", "Update"), "pj_event", Set.of("Insert"), "pj_command", Set.of("Insert"),
                    "pj_action", Set.of("Insert"), "pj_lease", Set.of("Insert")));

    private AccountState() {
    }

    /** 利用者の今の状態。 */
    static DatabaseAccount.State of(Connection master, DatabaseAccount account, String schema) throws SQLException {
        int others;
        try (PreparedStatement statement = master.prepareStatement("SELECT COUNT(*) FROM mysql.user WHERE user = ? AND host <> ?")) {
            statement.setString(1, account.name());
            statement.setString(2, account.host());
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                others = result.getInt(1);
            }
        }
        try (PreparedStatement statement = master.prepareStatement("SELECT plugin, ssl_type, account_locked, password_expired, "
                + "JSON_CONTAINS_PATH(COALESCE(user_attributes, JSON_OBJECT()), 'one', '$.additional_password'), password_lifetime, "
                + "max_questions, max_updates, max_connections, max_user_connections, "
                + "COALESCE(JSON_UNQUOTE(JSON_EXTRACT(user_attributes, '$.Password_locking.failed_login_attempts')), '0'), "
                + "COALESCE(password_reuse_history, 0) + COALESCE(password_reuse_time, 0) "
                + "FROM mysql.user WHERE user = ? AND host = ?")) {
            statement.setString(1, account.name());
            statement.setString(2, account.host());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return DatabaseAccount.State.absent(others);
                }
                String plugin = result.getString(1);
                String tls = result.getString(2);
                boolean locked = "Y".equalsIgnoreCase(result.getString(3));
                boolean expired = "Y".equalsIgnoreCase(result.getString(4));
                boolean second = result.getInt(5) == 1;
                List<String> limits = new ArrayList<>();
                int lifetime = result.getInt(6);
                if (!result.wasNull() && lifetime != 0) {
                    limits.add("password の期限 " + lifetime + " 日");
                }
                if (result.getLong(7) + result.getLong(8) + result.getLong(9) + result.getLong(10) > 0) {
                    limits.add("文・接続の数の上限");
                }
                if (!"0".equals(result.getString(11))) {
                    limits.add("login の失敗での lock");
                }
                if (result.getLong(12) > 0) {
                    limits.add("password の再利用の制限");
                }
                List<String> grants = MigratorConnections.rows(master, account.showGrants()).stream().map(row -> row.get(0)).toList();
                // 表の単位の権限だけを持つ利用者（保全の記録の DB の app 用の利用者）は、表ごとに読む
                return new DatabaseAccount.State(true, others, plugin, tls == null ? "" : tls, locked, expired, second,
                        String.join("、", limits), account.tables().isEmpty() ? DatabasePrivileges.read(schema, grants)
                        : DatabasePrivileges.readTables(schema, grants));
            }
        }
    }

    /** schema の文字集合と照合順序を {@code values} の形で（無ければ {@code null}）。 */
    static Map<String, String> schema(Connection master, String schema) throws SQLException {
        try (PreparedStatement statement = master.prepareStatement("SELECT default_character_set_name, default_collation_name "
                + "FROM information_schema.schemata WHERE schema_name = ?")) {
            statement.setString(1, schema);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? Map.of("schema_character_set", result.getString(1), "schema_collation", result.getString(2)) : null;
            }
        }
    }

    /** schema にある表の名前（schema が無ければ空）。 */
    static Set<String> tables(Connection master, String schema) throws SQLException {
        try (PreparedStatement statement = master.prepareStatement("SELECT table_name FROM information_schema.tables WHERE table_schema = ?")) {
            statement.setString(1, schema);
            try (ResultSet result = statement.executeQuery()) {
                Set<String> names = new TreeSet<>();
                while (result.next()) {
                    names.add(result.getString(1));
                }
                return names;
            }
        }
    }

    /** schema の単位の GRANT の名前の下線を、server が任意の1文字と読むか（{@code partial_revokes} が有効なら、文字どおりに読む）。 */
    static boolean wildcard(Connection master) throws SQLException {
        return "0".equals(MigratorConnections.scalar(master, "SELECT @@GLOBAL.partial_revokes"));
    }

    /** 匿名の利用者の数。 */
    static long anonymous(Connection master) throws SQLException {
        return MigratorConnections.count(master, "SELECT COUNT(*) FROM mysql.user WHERE user = ''");
    }

    /** 名前の無い利用者（誰でも）に付いた、schema の単位の権限の数（古い MySQL の {@code test} の schema の既定を含む）。 */
    static long openGrants(Connection master) throws SQLException {
        return MigratorConnections.count(master, "SELECT COUNT(*) FROM mysql.db WHERE user = ''");
    }

    /** server から見える、この接続の接続元（host 名の時もある）。 */
    static String clientAddress(Connection master) throws SQLException {
        return MigratorConnections.scalar(master, "SELECT SUBSTRING_INDEX(USER(), '@', -1)");
    }

    /** この接続の利用者（master）の、名前と接続元の組（{@code SHOW GRANTS} の対象と同じ）。 */
    static Login current(Connection master) throws SQLException {
        String user = MigratorConnections.scalar(master, "SELECT CURRENT_USER()");
        int at = user.lastIndexOf('@');
        return new Login(user.substring(0, at), user.substring(at + 1));
    }

    /** 利用者の名前と接続元の組。 */
    record Login(String user, String host) {

        String key() {
            return user + "@" + host;
        }
    }

    /**
     * master（名前と接続元の組。同じ名前で別の接続元の利用者は数える）と内部の利用者の外の、DB 全体を管理できる（root 相当の）利用者の名前。
     * 強い権限・動的な権限・他の利用者として振る舞う権限（PROXY）・{@code mysql} の schema を書き換える権限を見る。
     */
    static List<String> administrators(Connection master, Login masterLogin) throws SQLException {
        return names(master, "SELECT DISTINCT user FROM (SELECT user, host FROM mysql.user WHERE 'Y' IN (Super_priv, Create_user_priv, Grant_priv, "
                + "File_priv, Shutdown_priv, Create_role_priv, Drop_role_priv) UNION SELECT user, host FROM mysql.global_grants WHERE priv IN (" + POWERFUL
                + ") UNION SELECT to_user, to_host FROM mysql.role_edges WHERE from_user = 'rds_superuser_role' UNION SELECT user, host FROM mysql.proxies_priv "
                + "UNION SELECT user, host FROM mysql.db WHERE 'mysql' LIKE db AND 'Y' IN (" + String.join(", ", SCHEMA_COLUMNS) + ") "
                + "UNION SELECT user, host FROM mysql.tables_priv WHERE db = 'mysql' AND (" + WRITE_PRIVILEGES.stream().sorted()
                .map(name -> "FIND_IN_SET('" + name + "', table_priv) > 0").collect(Collectors.joining(" OR ")) + ")) strong "
                + "WHERE user NOT IN (" + INTERNAL + ") AND NOT (user = ? AND host = ?)", masterLogin.user(), masterLogin.host());
    }

    /**
     * 決めた利用者・master・内部の利用者を、role として受け取った利用者（{@code 受け取った利用者（渡した利用者 の権限）}）。MySQL は利用者を role として
     * 渡せ、受け取った利用者は {@code SET ROLE} で同じ権限を使える。何段に渡しても、最初の段で見つかる。
     */
    static List<String> roleHolders(Connection master, Login masterLogin, Set<String> expected) throws SQLException {
        List<String> sources = new ArrayList<>(expected);
        sources.add(masterLogin.key());
        String marks = String.join(", ", java.util.Collections.nCopies(sources.size(), "?"));
        try (PreparedStatement statement = master.prepareStatement("SELECT DISTINCT to_user, from_user FROM mysql.role_edges WHERE (from_user IN ("
                + INTERNAL + ") OR CONCAT(from_user, '@', from_host) IN (" + marks + ")) AND to_user NOT IN (" + INTERNAL + ") "
                + "AND NOT (to_user = ? AND to_host = ?) ORDER BY to_user, from_user")) {
            int index = 1;
            for (String source : sources) {
                statement.setString(index++, source);
            }
            statement.setString(index++, masterLogin.user());
            statement.setString(index, masterLogin.host());
            try (ResultSet result = statement.executeQuery()) {
                List<String> found = new ArrayList<>();
                while (result.next()) {
                    found.add(result.getString(1) + "（" + result.getString(2) + " の権限）");
                }
                return found;
            }
        }
    }

    /** 決めた利用者と内部の利用者の外の、全ての利用者の名前（記録）。 */
    static List<String> others(Connection master, Login masterLogin, Set<String> expected) throws SQLException {
        Set<String> names = new java.util.TreeSet<>();
        for (List<String> row : MigratorConnections.rows(master, "SELECT user, host FROM mysql.user WHERE user NOT IN (" + INTERNAL + ") ORDER BY user")) {
            String key = row.get(0) + "@" + row.get(1);
            if (!expected.contains(key) && !key.equals(masterLogin.key())) {
                names.add(row.get(0));
            }
        }
        return List.copyOf(names);
    }

    /**
     * 対象の schema を書き換えられる、決めた利用者の外の利用者（{@code 名前（範囲: 権限）}）。DB 全体・schema・表・列・routine の単位の権限を全て見る。
     *
     * @param expected     決めた利用者（{@code 名前@接続元}。同じ名前で別の接続元の利用者は数える）
     * @param tableWriters 決めた表への決めた書込みの権限だけを持つ利用者（正当。記録する）を足す先
     */
    static List<String> writers(Connection master, Login masterLogin, Set<String> expected, String schema, DatabaseKind kind,
                                Set<String> tableWriters) throws SQLException {
        Set<String> skipped = new HashSet<>(expected);
        skipped.add(masterLogin.key());
        List<String> found = new ArrayList<>();
        List<String> global = new ArrayList<>(WRITE_COLUMNS);
        global.addAll(List.of("Trigger_priv", "Event_priv"));
        for (List<String> row : MigratorConnections.rows(master, "SELECT user, host, " + granted(global) + " FROM mysql.user WHERE user NOT IN ("
                + INTERNAL + ") AND 'Y' IN (" + String.join(", ", global) + ") ORDER BY user, host")) {
            add(found, skipped, row, "DB 全体: " + row.get(2));
        }
        for (List<String> row : MigratorConnections.rows(master, "SELECT user, host, " + granted(SCHEMA_COLUMNS) + " FROM mysql.db WHERE '" + schema
                + "' LIKE db AND 'Y' IN (" + String.join(", ", SCHEMA_COLUMNS) + ") ORDER BY user, host")) {
            add(found, skipped, row, "schema: " + row.get(2));
        }
        Map<String, Set<String>> allowed = TABLE_WRITES.get(kind);
        Map<String, Set<String>> irregular = new TreeMap<>();
        Set<String> regular = new TreeSet<>();
        for (List<String> row : MigratorConnections.rows(master, "SELECT user, table_name, Table_priv, host FROM mysql.tables_priv WHERE db = '"
                + schema + "' ORDER BY user, host, table_name")) {
            Set<String> writes = writes(row.get(2));
            if (writes.isEmpty() || skipped.contains(row.get(0) + "@" + row.get(3))) {
                continue;
            }
            if (allowed.getOrDefault(row.get(1), Set.of()).containsAll(writes)) {
                regular.add(row.get(0));
            } else {
                irregular.computeIfAbsent(row.get(0), ignored -> new TreeSet<>()).add(row.get(1) + " " + String.join(",", writes));
            }
        }
        for (List<String> row : MigratorConnections.rows(master, "SELECT user, table_name, Column_priv, host FROM mysql.columns_priv WHERE db = '"
                + schema + "' ORDER BY user, host, table_name")) {
            if (!writes(row.get(2)).isEmpty() && !skipped.contains(row.get(0) + "@" + row.get(3))) {
                irregular.computeIfAbsent(row.get(0), ignored -> new TreeSet<>()).add(row.get(1) + " の列 " + String.join(",", writes(row.get(2))));
            }
        }
        for (List<String> row : MigratorConnections.rows(master, "SELECT user, routine_name, Proc_priv, host FROM mysql.procs_priv WHERE db = '"
                + schema + "' ORDER BY user, host, routine_name")) {
            if (!writes(row.get(2)).isEmpty() && !skipped.contains(row.get(0) + "@" + row.get(3))) {
                irregular.computeIfAbsent(row.get(0), ignored -> new TreeSet<>()).add("routine " + String.join(",", writes(row.get(2))));
            }
        }
        irregular.forEach((user, grants) -> found.add(user + "（表・列・routine: " + String.join("、", grants) + "）"));
        regular.removeAll(irregular.keySet());
        tableWriters.addAll(regular);
        return found;
    }

    /** {@code row} は利用者・接続元・権限の名前。 */
    private static void add(List<String> found, Set<String> skipped, List<String> row, String what) {
        if (!skipped.contains(row.get(0) + "@" + row.get(1))) {
            found.add(row.get(0) + "（" + what + "）");
        }
    }

    /** {@code Y} の権限の名前を並べる式。 */
    private static String granted(List<String> columns) {
        return "CONCAT_WS(',', " + columns.stream().map(column -> "IF(" + column + " = 'Y', '" + column.replace("_priv", "") + "', NULL)")
                .collect(Collectors.joining(", ")) + ")";
    }

    private static Set<String> writes(String privileges) {
        Set<String> writes = new TreeSet<>();
        for (String name : privileges == null ? new String[0] : privileges.split(",")) {
            if (WRITE_PRIVILEGES.contains(name)) {
                writes.add(name);
            }
        }
        return writes;
    }

    private static List<String> names(Connection master, String sql, String... parameters) throws SQLException {
        try (PreparedStatement statement = master.prepareStatement(sql + " ORDER BY user")) {
            for (int index = 0; index < parameters.length; index++) {
                statement.setString(index + 1, parameters[index]);
            }
            try (ResultSet result = statement.executeQuery()) {
                List<String> names = new ArrayList<>();
                while (result.next()) {
                    names.add(result.getString(1));
                }
                return names;
            }
        }
    }

    /** 証拠に出す名前の一覧（長さを抑える）。 */
    static String listed(List<String> names) {
        return names.isEmpty() ? "0 件" : names.size() + " 件: " + String.join("、", names.stream().limit(MAX_NAMES).toList())
                + (names.size() > MAX_NAMES ? " ほか" : "");
    }
}
