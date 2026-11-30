package com.ses.migrator;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RDS の master の接続で読む、利用者と schema の状態（読取りだけ）。password の hash は読まない（前の password が残っているかは、有無だけを読む）。
 */
final class AccountState {

    /** RDS と MySQL の内部の利用者と role。 */
    private static final String INTERNAL = "'rdsadmin', 'rdsrepladmin', 'rdsproxyadmin', 'rds_superuser_role', 'mysql.sys', 'mysql.session', "
            + "'mysql.infoschema'";
    /** DB 全体の管理ができる権限（root 相当）。 */
    private static final String POWERFUL = "'SYSTEM_USER', 'ROLE_ADMIN', 'SET_ANY_DEFINER', 'SET_USER_ID', 'CONNECTION_ADMIN', "
            + "'SYSTEM_VARIABLES_ADMIN', 'APPLICATION_PASSWORD_ADMIN', 'BINLOG_ADMIN', 'ENCRYPTION_KEY_ADMIN'";
    private static final int MAX_NAMES = 10;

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
                + "JSON_CONTAINS_PATH(COALESCE(user_attributes, JSON_OBJECT()), 'one', '$.additional_password') "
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
                List<String> grants = MigratorConnections.rows(master, account.showGrants()).stream().map(row -> row.get(0)).toList();
                return new DatabaseAccount.State(true, others, plugin, tls == null ? "" : tls, locked, expired, second,
                        DatabasePrivileges.read(schema, grants));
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

    /** schema の単位の GRANT の名前の下線を、server が任意の1文字と読むか（{@code partial_revokes} が有効なら、文字どおりに読む）。 */
    static boolean wildcard(Connection master) throws SQLException {
        return "0".equals(MigratorConnections.scalar(master, "SELECT @@GLOBAL.partial_revokes"));
    }

    /** 匿名の利用者の数。 */
    static long anonymous(Connection master) throws SQLException {
        return MigratorConnections.count(master, "SELECT COUNT(*) FROM mysql.user WHERE user = ''");
    }

    /** {@code test} の schema への、誰でも使える権限の数。 */
    static long testGrants(Connection master) throws SQLException {
        return MigratorConnections.count(master, "SELECT COUNT(*) FROM mysql.db WHERE user = '' OR db LIKE 'test%'");
    }

    /** master と内部の利用者の外の、DB 全体を管理できる（root 相当の）利用者の名前。 */
    static List<String> administrators(Connection master, String masterUser) throws SQLException {
        return names(master, "SELECT DISTINCT user FROM (SELECT user FROM mysql.user WHERE 'Y' IN (Super_priv, Create_user_priv, Grant_priv, "
                + "File_priv, Shutdown_priv, Create_role_priv, Drop_role_priv) UNION SELECT user FROM mysql.global_grants WHERE priv IN (" + POWERFUL
                + ") UNION SELECT to_user FROM mysql.role_edges WHERE from_user = 'rds_superuser_role') strong "
                + "WHERE user NOT IN (" + INTERNAL + ") AND user <> ?", masterUser);
    }

    /** 決めた利用者と内部の利用者の外の、全ての利用者の名前（記録）。 */
    static List<String> others(Connection master, String masterUser, Set<String> expected) throws SQLException {
        List<String> names = names(master, "SELECT DISTINCT user FROM mysql.user WHERE user NOT IN (" + INTERNAL + ") AND user <> ?", masterUser);
        return names.stream().filter(name -> !expected.contains(name)).toList();
    }

    /** 対象の schema を書き換えられる、決めた利用者の外の利用者の名前。 */
    static List<String> writers(Connection master, String masterUser, Set<String> expected, String schema) throws SQLException {
        List<String> names = names(master, "SELECT DISTINCT user FROM mysql.db WHERE 'Y' IN (Insert_priv, Update_priv, Delete_priv, Create_priv, "
                + "Drop_priv, Alter_priv, Index_priv, Trigger_priv, Event_priv, Create_routine_priv, Alter_routine_priv, Execute_priv) "
                + "AND '" + schema + "' LIKE db AND user <> ?", masterUser);
        return names.stream().filter(name -> !expected.contains(name)).toList();
    }

    private static List<String> names(Connection master, String sql, String masterUser) throws SQLException {
        try (PreparedStatement statement = master.prepareStatement(sql + " ORDER BY user")) {
            statement.setString(1, masterUser);
            try (ResultSet result = statement.executeQuery()) {
                List<String> names = new java.util.ArrayList<>();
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
