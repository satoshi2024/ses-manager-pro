package com.ses.migrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/** 初期管理者の password の渡し方（MySQL 不要）。平文か hash のどちらか一方だけ。値を message に出さない。 */
class AdminInitialPasswordTest {

    private static final BCryptPasswordEncoder BCRYPT = new BCryptPasswordEncoder();
    private static final String PUBLISHED = "$2a$10$b4R.5YvbxFPJ5C39IEFE/ua.G9F82I11lOAyGGNBvWJuLSVFUl41y";

    @Test
    void 平文はprocessの中でBCryptにし平文もhashも出力から消す() throws Exception {
        String plain = MigratorApplicationTest.secret();
        Map<String, String> values = Map.of(MigratorEnvironment.ADMIN_PASSWORD, plain);
        SecretRedactor redactor = SecretRedactor.of(values);

        AdminInitialPassword password = AdminInitialPassword.fromEnvironment(environment(values), redactor);

        assertThat(BCRYPT.matches(plain, password.hash())).isTrue();
        assertThat(password.hash()).startsWith("$2a$10$");
        assertThat(password.source()).doesNotContain(plain, password.hash());
        MigratorApplicationTest.assertNoSecret(redactor.redact("x " + plain + " y " + password.hash()), plain, password.hash());
    }

    @Test
    void hashはそのまま使う() throws Exception {
        String hash = BCRYPT.encode(MigratorApplicationTest.secret());

        assertThat(AdminInitialPassword.fromEnvironment(environment(Map.of(MigratorEnvironment.ADMIN_HASH, hash)),
                new SecretRedactor()).hash()).isEqualTo(hash);
    }

    @Test
    void 両方は終了code4で拒みどちらも無ければ無いことを返す() throws Exception {
        MigratorException both = failure(Map.of(MigratorEnvironment.ADMIN_HASH, BCRYPT.encode("x"),
                MigratorEnvironment.ADMIN_PASSWORD, MigratorApplicationTest.secret()));
        assertThat(both.exit()).isEqualTo(MigratorExit.PASSWORD_REJECTED);
        assertThat(both.getMessage()).contains("どちらか一方");
        assertThat(AdminInitialPassword.fromEnvironment(environment(Map.of()), new SecretRedactor())).isNull();
        assertThat(AdminInitialPassword.fromEnvironment(environment(Map.of(MigratorEnvironment.ADMIN_HASH, "",
                MigratorEnvironment.ADMIN_PASSWORD, " ")), new SecretRedactor())).as("空の値は渡していないのと同じ").isNull();
        assertThat(AdminInitialPassword.missing().exit()).isEqualTo(MigratorExit.PASSWORD_REJECTED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"Plain-Text-Passw0rd-By-Mistake", "$2a$09$abcdefghijklmnopqrstuuabcdefghijklmnopqrstuvwxyz01234",
            "$2a$10$short", PUBLISHED, "'; DROP TABLE sys_user; --"})
    void 使えないhashは終了code4で拒み値を出さない(String hash) {
        MigratorException failure = failure(Map.of(MigratorEnvironment.ADMIN_HASH, hash));

        assertThat(failure.exit()).isEqualTo(MigratorExit.PASSWORD_REJECTED);
        assertThat(failure.getMessage()).doesNotContain(hash);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "Short1", "Abcdef12345", "abcdefghijklmnop", "1234509876543", "ABCDEFGHIJKL!!!!",
            "admin123admin123", "MyPassword99xy", "xx-Passw0rd-77", "ChangeMe-2026-ab", "qwerty-2026-xyz", "a1234567890bcd",
            "SesManager2026a", "ses-manager-2026", "aaaaaaaaaaa1", "a1a1a1a1a1a1a1",
            "Good Value 1234xyz", "Tab\tValue1234xyz", "Newline1234xyz\n", "日本語のpassword1234", "ｆｕｌｌｗｉｄｔｈ１２３４"})
    void 使えない平文は終了code4で拒み値を出さない(String plain) {
        MigratorException failure = failure(Map.of(MigratorEnvironment.ADMIN_PASSWORD, plain));

        assertThat(failure).as(plain).isNotNull();
        assertThat(failure.exit()).isEqualTo(MigratorExit.PASSWORD_REJECTED);
        assertThat(failure.getMessage()).doesNotContain(plain.strip());
    }

    @Test
    void 長さの上限は72byteである() {
        String ok = "Zx9" + "kQ7mW2vB5t".repeat(7).substring(0, 69);
        assertThat(ok).hasSize(AdminInitialPassword.MAX_BYTES);
        assertThat(AdminInitialPassword.problem(ok)).isNull();
        assertThat(AdminInitialPassword.problem(ok + "a")).contains("72 byte");
        assertThat(AdminInitialPassword.problem("Zx9kQ7mW2vB5")).as("12 文字").isNull();
        assertThat(AdminInitialPassword.problem("Zx9kQ7mW2vB")).as("11 文字").contains("12 文字以上");
    }

    @Test
    void 初期の状態の条件は変更のSQLの条件と同じである() throws Exception {
        String script = Files.readString(Path.of("src/main/resources/db/migration-prod/" + AdminInitialPassword.SCRIPT));
        assertThat(condition(AdminInitialPassword.INITIAL_STATE_SQL)).isEqualTo(condition(script))
                .startsWith("username = 'admin' AND (password IS NULL OR password = 'admin123' OR ");
        // 検査に検出力があること: 引用符の中の値が同じでも、条件が増えれば違う（増えた条件で初期管理者が書き換わるのを見逃さない）
        for (String extra : List.of(" OR password_change_required = 1", " OR failed_count > 0", " OR 1 = 1")) {
            assertThat(condition(script.replaceFirst("\\);\\R\\s*END", java.util.regex.Matcher.quoteReplacement(extra + ");\nEND"))))
                    .as(extra).isNotEqualTo(condition(AdminInitialPassword.INITIAL_STATE_SQL));
        }
    }

    /** 初期の状態の条件（WHERE の全文）。注釈と空白の違いだけを除く。 */
    private static String condition(String sql) {
        String plain = sql.replaceAll("--[^\\n]*", "").replaceAll("\\s+", " ");
        int start = plain.indexOf("username = 'admin'");
        int end = plain.indexOf(';', start);
        return (end < 0 ? plain.substring(start) : plain.substring(start, end)).strip().replace("( ", "(").replace(" )", ")");
    }

    @Test
    void 初期管理者の指紋は値が変わった時だけ変わり値を含まない() throws Exception {
        String first = fingerprint(BCRYPT.encode("a"));
        String second = fingerprint(BCRYPT.encode("a"));
        assertThat(first).hasSize(64).doesNotContain("$").isNotEqualTo(second);
        assertThat(fingerprint("same")).isEqualTo(fingerprint("same"));
    }

    private static String fingerprint(String password) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:migrator-finger-" + UUID.randomUUID() + ";MODE=MySQL");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE sys_user (username VARCHAR(20), password VARCHAR(100))");
            statement.execute("INSERT INTO sys_user VALUES ('admin', '" + password + "')");
            return AdminInitialPassword.fingerprint(connection);
        }
    }

    @Test
    void 更新で何も渡さない時は初期の状態でないと確かめられた時だけ使い捨てのhashにする() throws Exception {
        String changed = BCRYPT.encode("changed-by-user");
        assertThat(forUpgrade(true, changed)).isNotNull().satisfies(password -> {
            assertThat(password.hash()).matches("\\$2a\\$10\\$[./A-Za-z0-9]{53}").isNotEqualTo(changed);
            assertThat(password.source()).contains("渡していない");
        });
        assertThat(forUpgrade(true, changed).hash()).as("毎回違う").isNotEqualTo(forUpgrade(true, changed).hash());
        for (String initial : new String[]{null, "admin123", PUBLISHED}) {
            MigratorException failure = catchThrowableOfType(() -> forUpgrade(true, initial), MigratorException.class);
            assertThat(failure).as("初期の状態").isNotNull();
            assertThat(failure.exit()).isEqualTo(MigratorExit.PASSWORD_REJECTED);
        }
        assertThat(catchThrowableOfType(() -> forUpgrade(false, changed), MigratorException.class).exit())
                .as("設定の変更が適用された記録が無い").isEqualTo(MigratorExit.PASSWORD_REJECTED);
    }

    private static AdminInitialPassword forUpgrade(boolean applied, String password) throws Exception {
        try (Connection connection = DriverManager.getConnection("jdbc:h2:mem:migrator-admin-" + UUID.randomUUID() + ";MODE=MySQL");
             Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE flyway_schema_history (script VARCHAR(100), success INT)");
            statement.execute("CREATE TABLE sys_user (username VARCHAR(20), password VARCHAR(100))");
            if (applied) {
                statement.execute("INSERT INTO flyway_schema_history VALUES ('" + AdminInitialPassword.SCRIPT + "', 1)");
            }
            statement.execute("INSERT INTO sys_user VALUES ('admin', " + (password == null ? "NULL" : "'" + password + "'") + ")");
            return AdminInitialPassword.forUpgrade(connection, new SecretRedactor());
        }
    }

    private static MigratorEnvironment environment(Map<String, String> values) throws MigratorException {
        return MigratorEnvironment.checked(new HashMap<>(values), new HashSet<>(List.of(MigratorEnvironment.ADMIN_HASH,
                MigratorEnvironment.ADMIN_PASSWORD)));
    }

    private static MigratorException failure(Map<String, String> values) {
        return catchThrowableOfType(() -> AdminInitialPassword.fromEnvironment(environment(values), new SecretRedactor()),
                MigratorException.class);
    }
}
