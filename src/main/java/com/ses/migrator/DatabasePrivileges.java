package com.ses.migrator;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * DB の利用者の権限。期待の一覧の原本で、配備手順書の記述との一致は {@code DatabasePrivilegesTest} が確かめる。
 * {@code SHOW GRANTS} の結果は、期待と完全に一致する時だけ通す（足りなくても多くても拒む）。読めない行も拒む。
 */
final class DatabasePrivileges {

    /** 業務の DB の変更に使う利用者（14）。 */
    static final Set<String> MIGRATOR = Set.of("CREATE", "ALTER", "DROP", "INDEX", "REFERENCES", "SELECT", "INSERT", "UPDATE",
            "DELETE", "CREATE TEMPORARY TABLES", "CREATE ROUTINE", "ALTER ROUTINE", "EXECUTE", "TRIGGER");
    /** app が使う利用者（4）。 */
    static final Set<String> APPLICATION = Set.of("SELECT", "INSERT", "UPDATE", "DELETE");
    /** 保全の記録の DB（Journal）の変更に使う利用者（9）。 */
    static final Set<String> JOURNAL_MIGRATOR =
            Set.of("CREATE", "ALTER", "DROP", "INDEX", "REFERENCES", "SELECT", "INSERT", "UPDATE", "DELETE");

    /**
     * 保全の記録の DB（Journal）の app 用の利用者（表の単位の権限だけ。schema の単位の権限は持たない）。app の起動時の検査
     * （{@code PrivacyJournalStartupVerifier} の appender の許可集合）と同じで、一致は {@code DatabasePrivilegesTest} が確かめる。記録を足す表の
     * {@code INSERT} のほかに書き換えられるのは、先頭の表（{@code pj_head}）の {@code UPDATE} だけで、{@code DELETE} はどの表にも無い。
     */
    static final Map<String, Set<String>> JOURNAL_APPENDER = journalAppender();

    /** schema の単位に付けられる権限の全て（{@code ALL PRIVILEGES} の中身。MySQL 8.4）。 */
    static final Set<String> SCHEMA_ALL = Set.of("SELECT", "INSERT", "UPDATE", "DELETE", "CREATE", "DROP", "REFERENCES", "INDEX", "ALTER",
            "CREATE TEMPORARY TABLES", "LOCK TABLES", "EXECUTE", "CREATE VIEW", "SHOW VIEW", "CREATE ROUTINE", "ALTER ROUTINE", "EVENT", "TRIGGER");

    /** 使ってはならない管理用の利用者（RDS の内部の利用者と、MySQL の管理者）。 */
    private static final Set<String> ADMINISTRATORS = Set.of("root", "rdsadmin", "rdsrepladmin", "rdsproxyadmin",
            "mysql.sys", "mysql.session", "mysql.infoschema", "");

    private static final Pattern GRANT = Pattern.compile("GRANT (.+?) ON (\\S+) TO .+");
    private static final String GLOBAL = "*.*";
    private static final String GRANT_OPTION = " WITH GRANT OPTION";

    private DatabasePrivileges() {
    }

    /** 期待と違う点（空なら一致）。 */
    static List<String> problems(Set<String> expected, String schema, List<String> grants, String currentUser,
                                 String currentRole, String mandatoryRoles) {
        List<String> problems = session(currentUser, currentRole, mandatoryRoles);
        Reading reading = read(schema, grants);
        problems.addAll(reading.irregular());
        Set<String> actual = reading.privileges();
        Set<String> missing = new TreeSet<>(expected);
        missing.removeAll(actual);
        if (!missing.isEmpty()) {
            problems.add("足りない権限: " + describe(missing));
        }
        Set<String> extra = new TreeSet<>(actual);
        extra.removeAll(expected);
        if (!extra.isEmpty()) {
            problems.add("余分な権限: " + describe(extra));
        }
        return problems;
    }

    /** 表の単位の権限だけを持つ利用者（保全の記録の DB の app 用の利用者）の、期待と違う点（空なら一致）。 */
    static List<String> tableProblems(Map<String, Set<String>> expected, String schema, List<String> grants, String currentUser,
                                      String currentRole, String mandatoryRoles) {
        List<String> problems = session(currentUser, currentRole, mandatoryRoles);
        Reading reading = readTables(schema, grants);
        problems.addAll(reading.irregular());
        List<String> missing = differences(expected, reading.tables());
        if (!missing.isEmpty()) {
            problems.add("足りない権限: " + String.join("、", missing));
        }
        List<String> extra = differences(reading.tables(), expected);
        if (!extra.isEmpty()) {
            problems.add("余分な権限: " + String.join("、", extra));
        }
        return problems;
    }

    /** 接続した利用者そのものの問題（管理用の利用者・全員に付く role・有効な role）。 */
    private static List<String> session(String currentUser, String currentRole, String mandatoryRoles) {
        List<String> problems = new ArrayList<>();
        String name = currentUser == null ? "" : currentUser.substring(0, Math.max(0, currentUser.lastIndexOf('@')));
        if (administrator(name)) {
            problems.add("管理用の利用者（master・root 等）では実行できません。専用の利用者を使ってください");
        }
        if (mandatoryRoles != null && !mandatoryRoles.isBlank()) {
            problems.add("全ての利用者に付く role（mandatory_roles）が設定されています。parameter group の mandatory_roles を空にしてください");
        }
        if (currentRole != null && !currentRole.isBlank() && !currentRole.equalsIgnoreCase("NONE")) {
            problems.add("role が有効になっています。role を外してください");
        }
        return problems;
    }

    /** {@code from} にあって {@code than} に無い、表ごとの権限（{@code 表 の 権限} の形。表の名前の順）。 */
    static List<String> differences(Map<String, Set<String>> from, Map<String, Set<String>> than) {
        List<String> found = new ArrayList<>();
        new TreeMap<>(from).forEach((table, names) -> {
            Set<String> rest = new TreeSet<>(names);
            rest.removeAll(than.getOrDefault(table, Set.of()));
            if (!rest.isEmpty()) {
                found.add(table + " の " + describe(rest));
            }
        });
        return found;
    }

    /**
     * {@code SHOW GRANTS} を読んだ結果。
     *
     * @param privileges 対象の schema への権限
     * @param forms      その権限が書かれている schema の書き方（下線を escape した形・しない形）
     * @param irregular  期待の形の外の物（DB 全体・他の schema・role・渡せる権限・読めない行。schema の単位の利用者では表の単位の権限、
     *                   表の単位の利用者では schema の単位の権限も）
     * @param tables     対象の schema の表ごとの権限（表の単位の利用者を読んだ時だけ。表の名前は小文字）
     */
    record Reading(Set<String> privileges, Set<String> forms, List<String> irregular, Map<String, Set<String>> tables) {

        Reading(Set<String> privileges, Set<String> forms, List<String> irregular) {
            this(privileges, forms, irregular, Map.of());
        }
    }

    static Reading read(String schema, List<String> grants) {
        Set<String> actual = new TreeSet<>();
        Set<String> forms = new TreeSet<>();
        List<String> irregular = new ArrayList<>();
        boolean usage = false;
        for (String line : grants) {
            if (line.endsWith(GRANT_OPTION) || line.contains(" GRANT OPTION")) {
                irregular.add("権限を他の利用者へ渡せる（GRANT OPTION）設定です。外してください");
            }
            Matcher grant = GRANT.matcher(line);
            if (!grant.matches()) {
                irregular.add(line.startsWith("REVOKE") ? "部分的な取消し（partial revoke）があります"
                        : "role の付与など、想定しない権限があります。role を外してください");
                continue;
            }
            String object = grant.group(2);
            Set<String> privileges = privileges(grant.group(1));
            if (object.equals(GLOBAL)) {
                if (privileges.equals(Set.of("USAGE"))) {
                    usage = true;
                } else {
                    irregular.add("DB 全体への権限（ON *.*）があります: " + describe(privileges));
                }
            } else if (object.equals("`" + schema + "`.*") || object.equals("`" + escaped(schema) + "`.*")) {
                actual.addAll(privileges);
                forms.add(object.substring(1, object.length() - "`.*".length()));
            } else {
                irregular.add("対象の schema の外、または表・列・routine の単位の権限があります");
            }
        }
        if (!usage) {
            irregular.add("利用者の権限の一覧を確かめられません（GRANT USAGE の行が無い）");
        }
        return new Reading(actual, forms, irregular);
    }

    /**
     * 表の単位の権限だけを持つ利用者の {@code SHOW GRANTS} を読む。対象の schema の表への権限だけを {@code tables} に入れ、schema の単位・DB 全体・
     * 他の schema・列・routine・role・渡せる権限・読めない行は {@code irregular} にする。
     */
    static Reading readTables(String schema, List<String> grants) {
        Map<String, Set<String>> tables = new TreeMap<>();
        List<String> irregular = new ArrayList<>();
        boolean usage = false;
        String prefix = "`" + schema + "`.`";
        for (String line : grants) {
            if (line.endsWith(GRANT_OPTION) || line.contains(" GRANT OPTION")) {
                irregular.add("権限を他の利用者へ渡せる（GRANT OPTION）設定です。外してください");
            }
            Matcher grant = GRANT.matcher(line);
            if (!grant.matches()) {
                irregular.add(line.startsWith("REVOKE") ? "部分的な取消し（partial revoke）があります"
                        : "role の付与など、想定しない権限があります。role を外してください");
                continue;
            }
            String object = grant.group(2);
            Set<String> privileges = privileges(grant.group(1));
            if (object.equals(GLOBAL)) {
                if (privileges.equals(Set.of("USAGE"))) {
                    usage = true;
                } else {
                    irregular.add("DB 全体への権限（ON *.*）があります: " + describe(privileges));
                }
            } else if (object.equals("`" + schema + "`.*") || object.equals("`" + escaped(schema) + "`.*")) {
                irregular.add("schema の単位の権限（" + describe(privileges) + "）があります。この利用者は表の単位の権限だけを持ちます。DB の管理者が REVOKE "
                        + describe(privileges) + " ON " + object + " FROM <この利用者> で外してください");
            } else if (object.startsWith(prefix) && object.endsWith("`") && object.length() > prefix.length() + 1 && grant.group(1).indexOf('(') < 0) {
                tables.computeIfAbsent(object.substring(prefix.length(), object.length() - 1).toLowerCase(Locale.ROOT), ignored -> new TreeSet<>())
                        .addAll(privileges);
            } else {
                irregular.add("対象の schema の外、または列・routine の単位の権限があります");
            }
        }
        if (!usage) {
            irregular.add("利用者の権限の一覧を確かめられません（GRANT USAGE の行が無い）");
        }
        return new Reading(Set.of(), Set.of(), irregular, tables);
    }

    /** schema の名前の下線を escape する（schema の単位の GRANT では、下線は任意の1文字に一致するため）。 */
    static String escaped(String schema) {
        return schema.replace("_", "\\_");
    }

    /** 使ってはならない管理用の利用者の名前か。 */
    static boolean administrator(String name) {
        return ADMINISTRATORS.contains(name.toLowerCase(Locale.ROOT));
    }

    static String describe(Set<String> privileges) {
        return String.join(", ", new TreeSet<>(privileges));
    }

    private static Map<String, Set<String>> journalAppender() {
        Map<String, Set<String>> tables = new TreeMap<>();
        tables.put("pj_head", Set.of("SELECT", "INSERT", "UPDATE"));
        for (String table : List.of("pj_event", "pj_command", "pj_action", "pj_lease")) {
            tables.put(table, Set.of("SELECT", "INSERT"));
        }
        tables.put("flyway_schema_history_privacy_journal", Set.of("SELECT"));
        return Collections.unmodifiableMap(tables);
    }

    private static Set<String> privileges(String list) {
        Set<String> names = new TreeSet<>();
        for (String name : list.split(",")) {
            names.add(name.strip().toUpperCase(Locale.ROOT));
        }
        return names;
    }
}
