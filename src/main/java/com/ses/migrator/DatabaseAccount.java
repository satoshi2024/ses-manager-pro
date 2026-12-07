package com.ses.migrator;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 作る（確かめる）DB の利用者。状態（{@link State}）から、期待とちょうど同じにするための文（{@link Plan}）を決める。DB には触れない。
 *
 * <p><b>自動で直すのは、対象の schema への権限の過不足と、暗号化の必須だけ。</b>DB 全体への権限・他の schema・role・渡せる権限・別の host の
 * 同じ名前・login の方式の違いは、直さずに拒む（名前を間違えて、管理用の利用者や他の product の利用者の権限を剥がさないため）。
 * 利用者を DROP しない・改名しない（trigger の所有者がいなくなり、業務の書込みが失敗する）。password は、作る時と、引数で求められた時だけ変える。
 * 文に入る値は決めた文字だけにし（{@link #NAME}・{@link #host}・{@link #PASSWORD}）、文の組立てで意味が変わらないようにする。</p>
 *
 * <p>表の単位の権限だけを持つ利用者（保全の記録の DB の app 用の利用者。{@code tables} が空でない）は、足りない権限だけを付け、余分な権限は
 * 外さずに拒む（記録を守る権限の過不足を、黙って直さない）。表は先に作ってある物だけ（MySQL は無い表への GRANT を拒む）。</p>
 *
 * @param host       login を許す接続元（MySQL 8.0.23 からの CIDR の書き方）
 * @param privileges 対象の schema への権限（表の単位の利用者では空）
 * @param tables     表ごとの権限（schema の単位の利用者では空）
 */
record DatabaseAccount(Role role, String name, String host, Set<String> privileges, Map<String, Set<String>> tables, String password) {

    /** schema の単位の権限を持つ利用者。 */
    DatabaseAccount(Role role, String name, String host, Set<String> privileges, String password) {
        this(role, name, host, privileges, Map.of(), password);
    }

    /** 利用者の役割。 */
    enum Role {

        MIGRATOR("migrator", "DB の変更に使う利用者"),
        APP("app", "app 用の利用者");

        private final String word;
        private final String label;

        Role(String word, String label) {
            this.word = word;
            this.label = label;
        }

        String word() {
            return word;
        }

        String label() {
            return label;
        }
    }

    static final Pattern NAME = Pattern.compile("[A-Za-z][A-Za-z0-9_]{0,31}");
    /** 文の中で意味を持つ文字（引用符・backslash・空白・制御文字）と ASCII の外を含まない。 */
    static final Pattern PASSWORD = Pattern.compile("[\\x21\\x23-\\x26\\x28-\\x5B\\x5D-\\x5F\\x61-\\x7E]{12,128}");
    static final String PLUGIN = "caching_sha2_password";
    private static final String ANY_TLS = "ANY";
    private static final Pattern CIDR = Pattern.compile("([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})\\.([0-9]{1,3})/([0-9]{1,2})");
    private static final int MIN_PREFIX = 16;

    /**
     * 実行する1つの文。{@code title} は証拠と log に出す（文そのものは出さない）。
     *
     * @param interrupted この文が失敗した時（前の文までは行った）の、次にすること（無ければ {@code null}。一般の案内を使う）
     */
    record Statement(String title, String sql, String interrupted) {

        Statement(String title, String sql) {
            this(title, sql, null);
        }

        /** password を含み得る文を出力へ混ぜない。 */
        @Override
        public String toString() {
            return title;
        }
    }

    /**
     * 今の状態。
     *
     * @param otherHosts     同じ名前で、host が違う利用者の数
     * @param secondPassword 前の password も使える（{@code RETAIN CURRENT PASSWORD} の後）
     * @param limits         この利用者だけの制限（password の期限・接続の数の上限・login の失敗での lock。無ければ空）
     * @param grants         {@code SHOW GRANTS} を読んだ結果（利用者がいなければ {@code null}）
     */
    record State(boolean exists, int otherHosts, String plugin, String tls, boolean locked, boolean expired, boolean secondPassword,
                 String limits, DatabasePrivileges.Reading grants) {

        static State absent(int otherHosts) {
            return new State(false, otherHosts, "", "", false, false, false, "", null);
        }
    }

    /** 期待との差。{@code refusals} が空の時だけ {@code statements} を実行してよい。 */
    record Plan(List<String> refusals, List<Statement> statements) {
    }

    /** 期待とちょうど同じにする文。 */
    Plan plan(State state, String schema, boolean wildcard) {
        if (!tables.isEmpty()) {
            return planTables(state, schema);
        }
        List<String> refusals = new ArrayList<>();
        List<Statement> statements = new ArrayList<>();
        otherHosts(state, refusals);
        if (!state.exists()) {
            statements.add(create());
            statements.add(grant(privileges, form(schema, wildcard)));
            return new Plan(refusals, statements);
        }
        unusable(state, refusals);
        refusals.addAll(state.grants().irregular());
        boolean all = state.grants().privileges().stream().anyMatch(name -> name.startsWith("ALL"));
        if (all) {
            // 「ALL PRIVILEGES」を外すと、要る権限まで一緒に外れて、動いている app が止まる。自動では直さず、要らない物だけを外させる
            Set<String> unwanted = new TreeSet<>(DatabasePrivileges.SCHEMA_ALL);
            unwanted.removeAll(privileges);
            refusals.add("この schema への全ての権限（ALL PRIVILEGES）が付いています。app を止めずに直すには、DB の管理者が REVOKE " + DatabasePrivileges.describe(unwanted)
                    + " ON `" + String.join("`.* と `", state.grants().forms()) + "`.* FROM <この利用者> を実行し（要らない権限だけが外れます）、この命令を実行し直して"
                    + "ください。REVOKE ALL PRIVILEGES は使わないでください（要る権限まで外れ、app が止まります）");
        }
        if (state.grants().forms().size() > 1) {
            refusals.add("同じ schema への権限が、下線の書き方の違う2つの形で付いています");
        }
        tls(state, refusals, statements);
        String form = state.grants().forms().isEmpty() ? form(schema, wildcard) : state.grants().forms().iterator().next();
        Set<String> missing = new TreeSet<>(privileges);
        missing.removeAll(state.grants().privileges());
        Set<String> extra = new TreeSet<>(state.grants().privileges());
        extra.removeAll(privileges);
        if (!missing.isEmpty()) {
            statements.add(grant(missing, form));
        }
        if (!extra.isEmpty()) {
            statements.add(new Statement(role.label() + "から余分な権限を外す（" + DatabasePrivileges.describe(extra) + "）",
                    "REVOKE " + DatabasePrivileges.describe(extra) + " ON `" + form + "`.* FROM " + quoted()));
        }
        // ALL PRIVILEGES は直さないので、直す文を並べない（check の「create で直せる違い」と矛盾させない）
        return new Plan(refusals, all ? List.of() : statements);
    }

    /** 表の単位の権限だけを持つ利用者の、期待とちょうど同じにする文。足りない権限だけを付け、余分な権限は拒む（自動では外さない）。 */
    private Plan planTables(State state, String schema) {
        List<String> refusals = new ArrayList<>();
        List<Statement> statements = new ArrayList<>();
        otherHosts(state, refusals);
        if (!state.exists()) {
            statements.add(create());
            tables.forEach((table, names) -> statements.add(grant(names, schema, table)));
            return new Plan(refusals, statements);
        }
        unusable(state, refusals);
        refusals.addAll(state.grants().irregular());
        tls(state, refusals, statements);
        Map<String, Set<String>> actual = state.grants().tables();
        tables.forEach((table, names) -> {
            Set<String> missing = new TreeSet<>(names);
            missing.removeAll(actual.getOrDefault(table, Set.of()));
            if (!missing.isEmpty()) {
                statements.add(grant(missing, schema, table));
            }
        });
        List<String> extra = DatabasePrivileges.differences(actual, tables);
        if (!extra.isEmpty()) {
            refusals.add("決めた物の外の権限が付いています（" + String.join("、", extra) + "）。自動では外しません。要らない物か確かめ、DB の管理者が REVOKE <権限> ON `"
                    + schema + "`.`<表>` FROM <この利用者> で外してから、この命令を実行し直してください");
        }
        return new Plan(refusals, statements);
    }

    private void otherHosts(State state, List<String> refusals) {
        if (state.otherHosts() > 0) {
            refusals.add("同じ名前で接続元（host）の違う利用者が " + state.otherHosts() + " 件あります。1つの名前には1つの接続元だけを使います");
        }
    }

    /** 在る利用者の、直さずに拒む形（login の方式・lock・password の期限・この利用者だけの制限）。 */
    private static void unusable(State state, List<String> refusals) {
        if (!PLUGIN.equals(state.plugin())) {
            refusals.add("login の方式が " + PLUGIN + " ではありません");
        }
        if (state.locked()) {
            refusals.add("利用者が lock されています（誰かが止めた可能性があります）");
        }
        if (state.expired()) {
            refusals.add("password の期限が切れています");
        }
        if (!state.limits().isEmpty()) {
            refusals.add("この利用者だけの制限が付いています（" + state.limits() + "）。後から接続できなくなるのを防ぐため、DB の管理者が ALTER USER で外して"
                    + "ください（PASSWORD EXPIRE DEFAULT、WITH MAX_QUERIES_PER_HOUR 0 MAX_UPDATES_PER_HOUR 0 MAX_CONNECTIONS_PER_HOUR 0 "
                    + "MAX_USER_CONNECTIONS 0、FAILED_LOGIN_ATTEMPTS 0 PASSWORD_LOCK_TIME 0）");
        }
    }

    /** 接続の暗号化。必須でなければ必須にし、証明書の指定のある形なら拒む。 */
    private void tls(State state, List<String> refusals, List<Statement> statements) {
        if (state.tls().isEmpty()) {
            statements.add(new Statement(role.label() + "の接続に暗号化を必須にする", "ALTER USER " + quoted() + " REQUIRE SSL"));
        } else if (!ANY_TLS.equals(state.tls())) {
            refusals.add("接続に、証明書の指定のある暗号化を求めています（" + state.tls() + "）");
        }
    }

    private Statement create() {
        return new Statement(role.label() + "を作る", "CREATE USER " + quoted() + " IDENTIFIED WITH " + PLUGIN + " BY '" + password + "' REQUIRE SSL");
    }

    /** 新しい password にする。前の password も使えるまま残す（app を順に替える間、止めないため）。 */
    Statement rotate() {
        return new Statement(role.label() + "の password を替える（前の password も使えるまま残す）",
                "ALTER USER " + quoted() + " IDENTIFIED BY '" + password + "' RETAIN CURRENT PASSWORD");
    }

    /**
     * 渡された password だけを残す（前の password を使えなくする）。1つ目の文で渡された password を今の password にし（RETAIN を付けないので、
     * 前の password はこの文では変わらない）、2つ目の文で前の password を捨てる。前の password（替える前の値）と今の password（新しい値）の
     * どちらを渡しても、残るのは渡した物だけになる: 今の値（AWSCURRENT）を渡せば、替え終えたか、替えるのをやめたかに合わせて、動いている app が
     * 使う password が残る。
     */
    List<Statement> keepOnly() {
        return List.of(new Statement(role.label() + "の password を、渡された password にする（前の password は、まだ使える）",
                        "ALTER USER " + quoted() + " IDENTIFIED BY '" + password + "'"),
                new Statement(role.label() + "の、渡された password の外の password を使えなくする", "ALTER USER " + quoted() + " DISCARD OLD PASSWORD",
                        "渡された password は今の password になりました（他の password も、まだ使える場合があります。app は止まっていません）。理由を直してから、"
                                + "同じ命令を同じ引数で、もう一度実行してください（渡された password だけが残ります）。snapshot から戻さず、利用者と schema を削除しないで"
                                + "ください"));
    }

    /** {@code SHOW GRANTS FOR} の文。 */
    String showGrants() {
        return "SHOW GRANTS FOR " + quoted();
    }

    private Statement grant(Set<String> names, String form) {
        return new Statement(role.label() + "に権限を付ける（" + DatabasePrivileges.describe(names) + "）",
                "GRANT " + DatabasePrivileges.describe(names) + " ON `" + form + "`.* TO " + quoted());
    }

    /** 表の単位の GRANT（表の名前は code の定数だけ。表の単位では下線は文字どおり）。 */
    private Statement grant(Set<String> names, String schema, String table) {
        return new Statement(role.label() + "に表 " + table + " の権限を付ける（" + DatabasePrivileges.describe(names) + "）",
                "GRANT " + DatabasePrivileges.describe(names) + " ON `" + schema + "`.`" + table + "` TO " + quoted());
    }

    /** schema の単位の GRANT では下線が任意の1文字に一致するため、escape する（server がそう読む設定の時）。 */
    private static String form(String schema, boolean wildcard) {
        return wildcard ? DatabasePrivileges.escaped(schema) : schema;
    }

    private String quoted() {
        return "'" + name + "'@'" + host + "'";
    }

    /** 利用者の名前。 */
    static String name(String option, String value) throws MigratorException {
        if (!NAME.matcher(value).matches() || DatabasePrivileges.administrator(value)) {
            throw new MigratorException(MigratorExit.USAGE, "--" + option + " は、英字で始まる英数字と _ の 32 文字以内の、専用の利用者名だけを書きます"
                    + "（管理用の利用者は使えません）");
        }
        return value;
    }

    /**
     * login を許す接続元。DB のある VPC の、app と移行用の task を動かす subnet を含む CIDR。{@code %}（どこからでも）は使わせない
     * （DB の security group を誤って広げた時の、最後の守りになる）。
     */
    static String host(String option, String value) throws MigratorException {
        Matcher matcher = CIDR.matcher(value);
        if (matcher.matches()) {
            long address = 0;
            boolean valid = true;
            for (int group = 1; group <= 4; group++) {
                int octet = Integer.parseInt(matcher.group(group));
                valid &= octet <= 255 && String.valueOf(octet).equals(matcher.group(group));
                address = address * 256 + octet;
            }
            int prefix = Integer.parseInt(matcher.group(5));
            valid &= prefix >= MIN_PREFIX && prefix <= 32 && String.valueOf(prefix).equals(matcher.group(5));
            if (valid && (address & ((1L << (32 - prefix)) - 1)) == 0 && privateAddress(address)) {
                return value;
            }
        }
        throw new MigratorException(MigratorExit.USAGE, "--" + option + " は、app と移行用の task を動かす subnet を含む private な IPv4 の範囲を、"
                + "10.0.0.0/16 の形で書きます（/" + MIN_PREFIX + " から /32。範囲の始めの address。% は使えません）");
    }

    private static boolean privateAddress(long address) {
        return address >>> 24 == 10 || address >>> 20 == (172 << 4 | 1) || address >>> 16 == (192 << 8 | 168) || address >>> 22 == (100 << 2 | 1);
    }

    /** login を許す接続元の範囲に、この address が入るか（IPv4 の address と読めなければ {@code null}）。 */
    static Boolean contains(String cidr, String address) {
        Matcher range = CIDR.matcher(cidr);
        if (!range.matches() || address == null || !address.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) {
            return null;
        }
        int shift = 32 - Integer.parseInt(range.group(5));
        long network = 0;
        long own = 0;
        String[] octets = address.split("\\.");
        for (int index = 0; index < 4; index++) {
            network = network * 256 + Integer.parseInt(range.group(index + 1));
            own = own * 256 + Integer.parseInt(octets[index]);
        }
        return network >>> shift == own >>> shift;
    }

    /** 作る利用者の password。 */
    static String password(MigratorEnvironment environment, String variable) throws MigratorException {
        String value = environment.requiredPassword(variable);
        if (!PASSWORD.matcher(value).matches()) {
            throw new MigratorException(MigratorExit.USAGE, "環境変数 " + variable + " は、12 文字以上 128 文字以下の半角の英数字と記号にしてください"
                    + "（' \" ` \\ と空白は使えません。Secrets Manager で生成する時は、この5つを除く文字に指定します）");
        }
        return value;
    }

    /** password を出力へ混ぜない。 */
    @Override
    public String toString() {
        return role.label();
    }
}
