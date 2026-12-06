package com.ses.migrator;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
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

    /**
     * {@code SHOW GRANTS} を読んだ結果。
     *
     * @param privileges 対象の schema への権限
     * @param forms      その権限が書かれている schema の書き方（下線を escape した形・しない形）
     * @param irregular  対象の schema への権限の外の物（DB 全体・他の schema・表の単位・role・渡せる権限・読めない行）
     */
    record Reading(Set<String> privileges, Set<String> forms, List<String> irregular) {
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

    private static Set<String> privileges(String list) {
        Set<String> names = new TreeSet<>();
        for (String name : list.split(",")) {
            names.add(name.strip().toUpperCase(Locale.ROOT));
        }
        return names;
    }
}
