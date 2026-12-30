package com.ses.migration;

import com.ses.config.ProductionSchemaVersionGuard;
import com.ses.test.MySQLContainer;
import com.ses.test.MySqlConstraintRejections;
import com.ses.test.MySqlTestImages;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.api.output.MigrateResult;
import org.flywaydb.core.api.output.ValidateResult;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.YamlPropertiesFactoryBean;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 本番初回導入（空DBへのfresh install）を、本番の専用Flyway jobと同じ設定で実MySQL上に再現する。
 *
 * <p>前提（2026-11-13 ユーザー決定）: 本番DBは未構築で、初回リリースは空DBへの新規導入である。
 * 配備は全停止方式で、migrationは専用のFlyway job（{@code mvn -Pprod-migrate}）が単独で実行し、
 * アプリinstanceは実行しない（{@code spring.flyway.enabled=false}）。本testはjobが読む
 * {@code ops/flyway/flyway-prod.conf} を同じparserで読み（{@link ProductionFlywayJobConfig}）、
 * jobと同じ設定key（環境変数が写されるkey）へ接続情報と初期管理者パスワードhashだけを足して空DBへ適用する。
 * callbackもjob設定のclass名から読み込む（{@code LegacyDatabaseFlywayCallback} と初期管理者hashの検査）。
 *
 * <p>既存testとの役割分担（重複させない）:
 * <ul>
 *   <li>{@link FlywayMigrationSmokeTest}: {@code classpath:db/migration} だけ・baseline設定なしで空DBへ
 *       通し適用し、個別のschema形状を検証する。本testはschema形状を再検証しない。</li>
 *   <li>{@link FlywayRepairRunbookTest}: 旧prod履歴（V10 checksum不一致）からのrepair経路。</li>
 *   <li>本test: job設定で、(1) 全migrationがsuccess=1・failed 0・pending 0、(2) 最新版 =
 *       {@link LatestMigrationVersion#LATEST}、(3) 初期adminが注入hashになり公開パスワードが残らず
 *       初回変更が要求されること（配備決定-3）、(4) V2 sampleと派生行が消えること（配備決定-1）、
 *       (5) 空DBではbaselineされずV1から適用されること、(6) 再migrateがno-opでvalidateが通り、
 *       secretを変えて再実行してもadminを書き換えないこと、(7) 起動時schema guardが通ること、
 *       (8) hashが未設定・空・BCrypt以外ならmigrationを1件も実行しないこと、を検証する。
 *       非空DBではbaselineが作動することも対照として示す。</li>
 * </ul>
 *
 * <p>本番secretは一切使わない。DB接続はTestcontainersの使い捨てrootだけを使い、初期管理者パスワードは
 * 実行ごとに乱数で生成してBCrypt化したhashを注入する。
 */
@Tag("mysql")
@Testcontainers
class FlywayProdFreshInstallMySqlTest {

    /**
     * 本番と同じ MySQL 8.4 LTS の digest で固定した既定image（{@link MySqlTestImages#DEFAULT_IMAGE}）を使う。解決順は
     * {@code -Dses.flyway.fresh-install.mysql-image}（従来の別名・最優先）→ {@code -Dses.test.mysql.image}
     * → 環境変数 {@code SES_TEST_MYSQL_IMAGE} → 既定値（{@link MySqlTestImages#freshInstallImage()}）。
     */
    private static final String MYSQL_IMAGE = MySqlTestImages.freshInstallImage();

    private static final String PROD_LOCATION = "classpath:db/migration-prod";
    private static final String ADMIN_PASSWORD_SCRIPT = "R__update_admin_password_bcrypt.sql";
    private static final String SAMPLE_DATA_SCRIPT = "R__remove_v2_sample_data.sql";
    /** 旧版の {@code R__update_admin_password_bcrypt.sql} が書いていた admin123 の公開BCrypt hash。 */
    private static final String PUBLISHED_ADMIN123_HASH =
            "$2a$10$b4R.5YvbxFPJ5C39IEFE/ua.G9F82I11lOAyGGNBvWJuLSVFUl41y";
    private static final Pattern BCRYPT = Pattern.compile("^\\$2[aby]\\$1[0-9]\\$[./A-Za-z0-9]{53}$");
    private static final Pattern VERSIONED_SQL = Pattern.compile("^V([0-9]+(?:[._][0-9]+)*)__.+\\.sql$");
    private static final String NON_EMPTY_DATABASE = "ses_prod_fresh_nonempty";
    private static final List<String> SAMPLE_TABLES =
            List.of("m_customer", "t_project", "t_engineer", "t_proposal", "t_contract");
    private static final SecureRandom RANDOM = new SecureRandom();

    @Container
    @SuppressWarnings("resource") // ライフサイクルは Testcontainers Extension が管理する。
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MYSQL_IMAGE)
            .withDatabaseName("ses_prod_fresh_install")
            .withUsername("root")
            .withPassword("ses")
            .withStartupTimeout(Duration.ofMinutes(10))
            .withStartupAttempts(3);

    @Test
    void 本番jobの設定で空DBへV1からLATESTまで適用しsampleを消し初期adminを注入hashにする() throws Exception {
        Map<String, String> conf = ProductionFlywayJobConfig.load();
        String url = jdbcUrl(MYSQL.getDatabaseName());
        String initialPassword = randomPassword();
        String initialHash = new BCryptPasswordEncoder().encode(initialPassword);

        try (Connection conn = connect(url); Statement st = conn.createStatement()) {
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM information_schema.tables "
                            + "WHERE table_schema = DATABASE()"),
                    "fresh installの前提: 対象schemaに表が1件も無いこと");
        }

        Flyway flyway = job(url, initialHash).load();
        int pendingBefore = flyway.info().pending().length;
        MigrateResult first = flyway.migrate();

        assertTrue(first.success, "job設定のmigrateが成功すること");
        assertEquals(pendingBefore, first.migrationsExecuted,
                "空DBでは解決済みの全migration（versioned + repeatable）が1回ずつ実行されること");

        try (Connection conn = connect(url); Statement st = conn.createStatement()) {
            assertHistoryAppliedFromV1WithoutBaseline(st, conf);
            assertAllResolvedMigrationsSucceeded(flyway);
            assertLatestVersion(st, flyway);
            assertRepeatablesAppliedAfterVersioned(st);
            assertInitialAdmin(st, initialPassword, initialHash);
            assertSampleDataAndDerivedRowsRemoved(st);
            assertNoSampleReferenceRemains(st);
            assertInitialRepairAndLedgerTables(st);
            assertNf07PrivacyFreshInstall(st);
            assertBackupQuiesceSignalTables(st);
            assertFeatureEnablementFreshInstall(st);
            assertLoginSecondFactorColumns(st);
            assertLocalAccountLifecycle(st);
            assertEquals(List.of(), rows(st, "SELECT routine_name FROM information_schema.routines "
                            + "WHERE routine_schema = DATABASE() ORDER BY routine_name"),
                    "migration用のhelper procedure（V102_1の残置分・admin scriptの一時procedureを含む）が残らないこと");
        }

        assertEquals(LatestMigrationVersion.LATEST,
                new ProductionSchemaVersionGuard(dataSource(url), ProductionFlywayJobConfig.locations(conf), false)
                        .verify(),
                "job適用後のDBに対して、prodの起動時schema guardが通ること（hashはアプリへ渡さない）");
        // 移行用のimageのDBの変更が途中で終わった印があれば、履歴の行が一致していてもアプリは起動しない。専用のjobも続きを適用しない。
        // 全ての適用が終わった印では、どちらも止めない
        try (Connection conn = connect(url); Statement st = conn.createStatement()) {
            for (String[] mark : new String[][]{{"SES_MIGRATOR|upgrade|APPLYING|202|203|", "stop"}, {"SES_MIGRATOR|upgrade|APPLIED|202|203|", "go"}}) {
                st.execute("ALTER TABLE flyway_schema_history COMMENT = '" + mark[0] + "'");
                try {
                    ProductionSchemaVersionGuard guard =
                            new ProductionSchemaVersionGuard(dataSource(url), ProductionFlywayJobConfig.locations(conf), false);
                    if ("stop".equals(mark[1])) {
                        assertTrue(assertThrows(IllegalStateException.class, guard::verify).getMessage()
                                .contains("DBの更新が途中で終わっているため起動を中止します"));
                    } else {
                        assertEquals(LatestMigrationVersion.LATEST, guard.verify());
                    }
                } finally {
                    st.execute("ALTER TABLE flyway_schema_history COMMENT = ''");
                }
            }
        }

        List<String> historyBefore;
        List<String> schemaBefore;
        String adminHashBefore;
        try (Connection conn = connect(url); Statement st = conn.createStatement()) {
            historyBefore = history(st);
            schemaBefore = schemaFingerprint(st);
            adminHashBefore = adminPassword(st);
        }

        // 次回のjob実行（同じsecret）を、新しいFlyway instanceで再現する。
        // LegacyDatabaseFlywayCallbackはt_bp_payment存在時に補償DDLを試みるため、schema全体の不変も確認する。
        Flyway rerun = job(url, initialHash).load();
        MigrateResult second = rerun.migrate();
        assertTrue(second.success, "2回目のmigrateも成功扱いであること");
        assertEquals(0, second.migrationsExecuted, "2回目のmigrateは1件も実行しない（no-op）");
        assertEquals(0, rerun.info().pending().length, "2回目のmigrate後もpendingが無いこと");

        ValidateResult validation = rerun.validateWithResult();
        assertTrue(validation.validationSuccessful,
                "job設定のvalidateが成功すること: " + validation.getAllErrorMessages());
        rerun.validate();

        try (Connection conn = connect(url); Statement st = conn.createStatement()) {
            assertEquals(historyBefore, history(st),
                    "2回目のmigrateでflyway_schema_historyが1行も変化しない（repeatableも再適用されない）");
            assertEquals(schemaBefore, schemaFingerprint(st),
                    "2回目のmigrate（BEFORE_MIGRATE callbackを含む）でschemaが変化しない");
            assertEquals(adminHashBefore, adminPassword(st),
                    "2回目のmigrateでadminのhashが書き換わらない");
        }

        // 初回ログイン前にsecretを入れ替えて再実行した場合。placeholderがchecksumへ入るため
        // admin scriptは再適用されるが、adminは既に注入済みhashなので書き換えない（一度だけ）。
        String rotatedHash = new BCryptPasswordEncoder().encode(randomPassword());
        Flyway rotated = job(url, rotatedHash).load();
        MigrateResult third = rotated.migrate();
        assertTrue(third.success, "secret入替後のmigrateも成功すること");
        assertEquals(1, third.migrationsExecuted, "checksumが変わったadmin scriptだけが再実行されること");
        ValidateResult rotatedValidation = rotated.validateWithResult();
        assertTrue(rotatedValidation.validationSuccessful,
                "secret入替後のvalidateが成功すること: " + rotatedValidation.getAllErrorMessages());

        try (Connection conn = connect(url); Statement st = conn.createStatement()) {
            assertEquals(initialHash, adminPassword(st),
                    "初回適用後は別のhashを注入してもadminのパスワードを書き換えない");
            assertEquals(1, scalar(st, "SELECT password_change_required FROM sys_user WHERE username = 'admin'"));
            assertEquals(schemaBefore, schemaFingerprint(st), "admin scriptの再実行でschemaが変化しない");
            assertEquals(historyBefore.size() + 1, history(st).size(), "admin scriptの履歴が1行だけ増える");
            assertEquals(2L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history WHERE script = '"
                    + ADMIN_PASSWORD_SCRIPT + "' AND success = 1"));
            assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history WHERE script = '"
                    + SAMPLE_DATA_SCRIPT + "'"), "sample削除は再実行されない");
            for (String table : SAMPLE_TABLES) {
                assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM " + table), table);
            }
        }
    }

    /**
     * 対照実験: baseline-on-migrate=true は「履歴表が無い非空schema」をV9としてbaselineする。
     * 空DB前提が崩れた（手作業で表が作られた等）状態でjobを流すと、V1〜V9を飛ばしてV10で失敗する。
     * 本番手順で「対象schemaが空であること」を事前確認する根拠であり、上のtestが
     * baseline設定を実際に有効化した状態で「baselineされない」ことを示している裏付けでもある。
     */
    @Test
    void 非空schemaではbaseline_on_migrateがV9へbaselineしV10で失敗する() throws Exception {
        Map<String, String> conf = ProductionFlywayJobConfig.load();
        String url = createDatabase(NON_EMPTY_DATABASE);
        try (Connection conn = connect(url); Statement st = conn.createStatement()) {
            st.execute("CREATE TABLE w1b3_stray_object (id INT PRIMARY KEY)");
        }

        Flyway flyway = job(url, new BCryptPasswordEncoder().encode(randomPassword())).load();
        assertThrows(FlywayException.class, flyway::migrate,
                "V1〜V9を飛ばしたschemaではV10のt_bp_payment参照で失敗すること");

        try (Connection conn = connect(url); Statement st = conn.createStatement()) {
            assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history "
                            + "WHERE type = 'BASELINE' AND version = '" + conf.get("flyway.baselineVersion") + "'"),
                    "非空schemaではbaseline-versionでBASELINE行が作られること");
            assertEquals(conf.get("flyway.baselineDescription"), queryString(st,
                    "SELECT description FROM flyway_schema_history WHERE type = 'BASELINE'"));
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history WHERE version = '1'"),
                    "baseline後はV1が適用されないこと");
            assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history "
                            + "WHERE version = '10' AND success = 0"),
                    "最初のpending（V10）がfailed行として残ること");
        }
    }

    /**
     * 配備決定-3のfail-closed: 初期管理者hash（環境変数 FLYWAY_PLACEHOLDERS_ADMIN_INITIAL_PASSWORD_HASH）が
     * 未設定・空・BCrypt以外・公開済みhashなら、migrationを1件も実行せずにjobが失敗し、起動時guardも通らない。
     * 失敗messageへ注入値を出さないことも確認する（job logへhashや平文を残さない）。
     */
    @Test
    void 初期管理者hashが未設定_空_BCrypt以外ならmigrationを1件も実行せずに失敗する() throws Exception {
        Map<String, String> cases = new LinkedHashMap<>();
        cases.put("missing", null);
        cases.put("empty", "");
        cases.put("blank", "   ");
        cases.put("plaintext", "Plain-Initial-" + randomPassword());
        cases.put("lowcost", new BCryptPasswordEncoder(4).encode(randomPassword()));
        cases.put("published", PUBLISHED_ADMIN123_HASH);
        Map<String, String> conf = ProductionFlywayJobConfig.load();

        for (Map.Entry<String, String> entry : cases.entrySet()) {
            String url = createDatabase("ses_prod_admin_hash_" + entry.getKey());
            String value = entry.getValue();

            FlywayException failure = assertThrows(FlywayException.class, () -> job(url, value).load().migrate(),
                    "初期管理者hashが不正ならjobが失敗すること: " + entry.getKey());
            if (value != null && !value.isBlank()) {
                assertFalse(causeChainMessages(failure).contains(value),
                        "失敗messageへ注入値を出さないこと: " + entry.getKey());
            }

            try (Connection conn = connect(url); Statement st = conn.createStatement()) {
                assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM information_schema.tables "
                                + "WHERE table_schema = DATABASE() AND table_name <> 'flyway_schema_history'"),
                        "migrationが1件も実行されていないこと: " + entry.getKey());
                if (scalar(st, "SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE() "
                        + "AND table_name = 'flyway_schema_history'") == 1L) {
                    assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history"),
                            "履歴行が1件も無いこと（repairなしで再実行できる）: " + entry.getKey());
                }
            }
            ProductionSchemaVersionGuard guard = new ProductionSchemaVersionGuard(
                    dataSource(url), ProductionFlywayJobConfig.locations(conf), false);
            assertThrows(IllegalStateException.class, guard::verify,
                    "job未完了のDBではアプリが起動しないこと: " + entry.getKey());
        }
    }

    // ---------------------------------------------------------------------
    // 検証
    // ---------------------------------------------------------------------

    private void assertHistoryAppliedFromV1WithoutBaseline(Statement st, Map<String, String> conf)
            throws Exception {
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history WHERE success = 0"),
                "failed migrationが0件であること");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history WHERE type = 'BASELINE'"),
                "空DBではbaseline-on-migrateがBASELINE行を作らないこと");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history WHERE description = '"
                        + conf.get("flyway.baselineDescription").replace("'", "''") + "'"),
                "baseline-descriptionの行が存在しないこと");
        assertEquals(List.of(), rows(st, "SELECT CONCAT(COALESCE(version, '<R>'), ':', type) "
                        + "FROM flyway_schema_history WHERE type NOT IN ('SQL', 'JDBC') ORDER BY installed_rank"),
                "履歴はSQL/JDBC migrationだけで構成されること");
        assertEquals("1", queryString(st,
                        "SELECT version FROM flyway_schema_history ORDER BY installed_rank LIMIT 1"),
                "最初の履歴行がV1であること（V9 baselineからの開始ではない）");

        // baseline-version以下（V1〜V9）がSQLとして実際に適用されていること
        MigrationVersion baseline = MigrationVersion.fromVersion(conf.get("flyway.baselineVersion"));
        Set<String> expectedUpToBaseline = new TreeSet<>();
        for (String version : versionedSqlVersionsOnClasspath()) {
            if (MigrationVersion.fromVersion(version).compareTo(baseline) <= 0) {
                expectedUpToBaseline.add(version);
            }
        }
        assertFalse(expectedUpToBaseline.isEmpty(), "baseline-version以下のmigrationが解決できること");
        Set<String> appliedUpToBaseline = new TreeSet<>();
        for (String row : rows(st, "SELECT version FROM flyway_schema_history "
                + "WHERE type = 'SQL' AND success = 1 AND version IS NOT NULL")) {
            if (MigrationVersion.fromVersion(row).compareTo(baseline) <= 0) {
                appliedUpToBaseline.add(row);
            }
        }
        assertEquals(expectedUpToBaseline, appliedUpToBaseline,
                "V1〜V" + baseline.getVersion() + " が飛ばされずに適用されていること");

        // classpathのversioned SQLが過不足なく1回ずつ適用されていること（Java migrationはJDBC行）
        Set<String> appliedSql = new TreeSet<>(rows(st, "SELECT version FROM flyway_schema_history "
                + "WHERE type = 'SQL' AND version IS NOT NULL"));
        assertEquals(versionedSqlVersionsOnClasspath(), appliedSql,
                "db/migration のversioned SQLが全件適用されていること（db/migration-prodはversionedを持たない）");
        assertEquals(List.of("74.3"), rows(st, "SELECT version FROM flyway_schema_history "
                        + "WHERE type = 'JDBC' ORDER BY installed_rank"),
                "Java migration（db.migration.V74_3）がclasspath locationから解決・適用されること");
        assertEquals(scalar(st, "SELECT COUNT(DISTINCT version) FROM flyway_schema_history WHERE version IS NOT NULL"),
                scalar(st, "SELECT COUNT(*) FROM flyway_schema_history WHERE version IS NOT NULL"),
                "同一versionの履歴行が重複しないこと");
    }

    private void assertAllResolvedMigrationsSucceeded(Flyway flyway) {
        List<String> notSucceeded = new ArrayList<>();
        for (MigrationInfo info : flyway.info().all()) {
            if (info.getState() != MigrationState.SUCCESS) {
                notSucceeded.add(info.getScript() + "=" + info.getState());
            }
        }
        assertEquals(List.of(), notSucceeded,
                "解決済みmigrationは全てSUCCESS（PENDING/FAILED/IGNORED/OUT_OF_ORDER/FUTURE等が無い）");
        assertEquals(0, flyway.info().pending().length, "pending migrationが無いこと");
    }

    private void assertLatestVersion(Statement st, Flyway flyway) throws Exception {
        MigrationInfo current = flyway.info().current();
        assertTrue(current != null && current.getVersion() != null, "current versionが解決できること");
        assertEquals(LatestMigrationVersion.LATEST, current.getVersion().getVersion(),
                "Flywayのcurrent versionがLatestMigrationVersion.LATESTと一致すること");

        MigrationVersion max = null;
        for (String version : rows(st, "SELECT version FROM flyway_schema_history "
                + "WHERE version IS NOT NULL AND success = 1")) {
            MigrationVersion candidate = MigrationVersion.fromVersion(version);
            if (max == null || candidate.compareTo(max) > 0) {
                max = candidate;
            }
        }
        assertTrue(max != null, "成功済みversioned migrationが存在すること");
        assertEquals(LatestMigrationVersion.LATEST, max.getVersion(),
                "履歴の最大version（数値比較）がLatestMigrationVersion.LATESTと一致すること");
    }

    private void assertRepeatablesAppliedAfterVersioned(Statement st) throws Exception {
        Set<String> expectedRepeatables = new TreeSet<>();
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        for (String location : List.of("classpath*:db/migration/R__*.sql", "classpath*:db/migration-prod/R__*.sql")) {
            for (Resource resource : resolver.getResources(location)) {
                expectedRepeatables.add(resource.getFilename());
            }
        }
        assertTrue(expectedRepeatables.contains(ADMIN_PASSWORD_SCRIPT),
                "db/migration-prod に " + ADMIN_PASSWORD_SCRIPT + " が存在すること");
        assertTrue(expectedRepeatables.contains(SAMPLE_DATA_SCRIPT),
                "db/migration-prod に " + SAMPLE_DATA_SCRIPT + " が存在すること");
        assertEquals(0, resolver.getResources("classpath*:" + PROD_LOCATION.substring("classpath:".length())
                        + "/**/V*").length,
                "db/migration-prod はversioned migrationを持たない（db/migrationとversion空間を共有しない）");

        assertEquals(expectedRepeatables, new TreeSet<>(rows(st, "SELECT script FROM flyway_schema_history "
                        + "WHERE version IS NULL AND success = 1")),
                "全repeatable migrationが1回ずつ成功していること");
        long maxVersionedRank = scalar(st, "SELECT MAX(installed_rank) FROM flyway_schema_history "
                + "WHERE version IS NOT NULL");
        for (String script : List.of(ADMIN_PASSWORD_SCRIPT, SAMPLE_DATA_SCRIPT)) {
            long rank = scalar(st, "SELECT installed_rank FROM flyway_schema_history WHERE script = '" + script + "'");
            assertTrue(rank > maxVersionedRank, script + " はversioned migrationの後に適用されること");
        }
    }

    /** 配備決定-3: 注入hash・公開パスワード無し・初回変更要求。 */
    private void assertInitialAdmin(Statement st, String initialPassword, String initialHash) throws Exception {
        assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM sys_user"),
                "fresh installのaccountはV2のadmin 1件だけであること");
        String hash = adminPassword(st);
        assertEquals(initialHash, hash, "adminのpasswordが配備時に注入したhashそのものであること");
        assertTrue(BCRYPT.matcher(hash).matches(), "adminのpasswordがBCrypt形式であること");
        BCryptPasswordEncoder encoder = new BCryptPasswordEncoder();
        assertTrue(encoder.matches(initialPassword, hash), "注入hashは配備時に生成した初期パスワードと照合できること");
        assertFalse(encoder.matches("admin123", hash), "V2の公開初期パスワード admin123 では認証できないこと");
        assertNotEquals("admin123", hash, "平文の初期passwordが残っていないこと");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM sys_user WHERE password = '" + PUBLISHED_ADMIN123_HASH + "'"),
                "旧scriptが書いていた admin123 の公開hashがどのaccountにも無いこと");
        try (ResultSet rs = st.executeQuery("SELECT password_change_required, failed_count, locked_until, "
                + "role, status FROM sys_user WHERE username = 'admin'")) {
            assertTrue(rs.next());
            assertEquals(1, rs.getInt("password_change_required"), "初回ログイン時のパスワード変更が要求されること");
            assertEquals(0, rs.getInt("failed_count"));
            assertNull(rs.getTimestamp("locked_until"));
            assertEquals("管理者", rs.getString("role"));
            assertEquals(1, rs.getInt("status"));
        }
    }

    /**
     * 配備決定-1: V2 sample（顧客3・案件3・要員3・提案2・契約1）と、後続migrationが派生させた行が残らない。
     * 派生元は {@code R__remove_v2_sample_data.sql} の冒頭に列挙している。
     */
    private void assertSampleDataAndDerivedRowsRemoved(Statement st) throws Exception {
        for (String table : SAMPLE_TABLES) {
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM " + table), "V2 sampleが残っていないこと: " + table);
        }
        for (String table : List.of(
                "t_customer_contact",              // V73 / V74_1 / R__crm（顧客担当者名の複製）
                "t_engineer_accounting_history",   // V61
                "nf02_nf03_ownership_repair_queue", // V169 / V177 / V178（従来は10行）
                "t_legal_entity_backfill_audit")) { // V158
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM " + table),
                    "V2 sampleから派生した行が残っていないこと: " + table);
        }
        assertEquals(List.of("0"), rows(st, "SELECT CAST(contract_id AS CHAR) FROM t_contract_acceptance_backfill "
                        + "ORDER BY contract_id"),
                "V80の完了marker（sentinel 0）だけが残り、sample契約の行は消えていること");
        // V60の移行組織はV2 sampleの有無と無関係に作られるため残す（要員の所属は要員と一緒に消える）
        assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM m_organization_unit "
                + "WHERE code = 'LEGACY' AND deleted_flag = 0"));
        assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM flyway_schema_history WHERE script = '"
                + SAMPLE_DATA_SCRIPT + "' AND success = 1"));
    }

    /**
     * 将来のmigrationが新しい派生先を作っても気付けるよう、削除後にsampleを指す行が無いことを列名から機械的に確かめる。
     * sample 5表は空なので、これらの列に値を持つ行は全て削除漏れである（V80のsentinel 0だけを除く）。
     */
    private void assertNoSampleReferenceRemains(Statement st) throws Exception {
        List<String> leftovers = new ArrayList<>();
        for (String column : rows(st, "SELECT CONCAT(c.table_name, '.', c.column_name) "
                + "FROM information_schema.columns c JOIN information_schema.tables t "
                + "ON t.table_schema = c.table_schema AND t.table_name = c.table_name AND t.table_type = 'BASE TABLE' "
                + "WHERE c.table_schema = DATABASE() "
                + "AND c.column_name IN ('customer_id', 'engineer_id', 'project_id', 'contract_id', 'proposal_id') "
                + "ORDER BY c.table_name, c.column_name")) {
            String table = column.substring(0, column.indexOf('.'));
            String name = column.substring(column.indexOf('.') + 1);
            String sentinel = "t_contract_acceptance_backfill".equals(table) ? " AND `" + name + "` <> 0" : "";
            long count = scalar(st, "SELECT COUNT(*) FROM `" + table + "` WHERE `" + name + "` IS NOT NULL" + sentinel);
            if (count > 0) {
                leftovers.add(column + "=" + count);
            }
        }
        for (String table : rows(st, "SELECT c1.table_name FROM information_schema.columns c1 "
                + "JOIN information_schema.columns c2 ON c2.table_schema = c1.table_schema "
                + "AND c2.table_name = c1.table_name AND c2.column_name = 'entity_id' "
                + "JOIN information_schema.tables t ON t.table_schema = c1.table_schema "
                + "AND t.table_name = c1.table_name AND t.table_type = 'BASE TABLE' "
                + "WHERE c1.table_schema = DATABASE() AND c1.column_name = 'entity_type' ORDER BY c1.table_name")) {
            long count = scalar(st, "SELECT COUNT(*) FROM `" + table + "` WHERE entity_type IN "
                    + "('CUSTOMER', 'ENGINEER', 'PROJECT', 'CONTRACT', 'PROPOSAL')");
            if (count > 0) {
                leftovers.add(table + ".entity_type=" + count);
            }
        }
        assertEquals(List.of(), leftovers,
                "削除したsampleを指す行が残っています。派生先をR__remove_v2_sample_data.sqlへ追加してください");
    }

    /**
     * 修復queue・台帳類の初期内容。V2 sampleの削除後は、空DBへのfresh installで作られる修復queue・台帳は全て空である
     * （従来は {@code nf02_nf03_ownership_repair_queue} にV2 sample由来の10行があった）。
     */
    private void assertInitialRepairAndLedgerTables(Statement st) throws Exception {
        for (String table : List.of(
                "t_nf09_scope_repair_queue",
                "nf02_nf03_ownership_repair_queue",
                "t_monthly_closing",
                "t_oidc_binding_review_inventory",
                "t_lifecycle_case_sequence",
                "m_report_schedule",
                "t_digital_invoice",
                "t_digital_invoice_event",
                "t_peppol_participant",
                "t_external_account_reference",
                "t_import_source_system",
                "t_import_mapping",
                "t_import_job",
                "t_import_validation_run",
                "t_import_validation_row",
                "t_import_identity_registry")) {
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM " + table),
                    "空DBへのfresh installでは0件であること: " + table);
        }
        assertEquals("[]", queryString(st,
                        "SELECT config_value FROM m_system_config WHERE config_key = 'closing.confirmed-months'"),
                "V35の旧月次締めJSONは空配列のままであること");
        assertTrue(queryString(st, "SELECT description FROM m_system_config "
                        + "WHERE config_key = 'closing.confirmed-months'").startsWith("【移行済・参照禁止】"),
                "V181:50-52で旧keyが参照禁止として注記されること");
    }

    /**
     * NF07 F1 + PERM（V190 / V191、deploy-runbook §3.4）と F2 catalog seed（V196・V197・V198）の新規導入直後の件数。
     * catalog 以外の F1表は行を持たず、catalog は tenant default の構造行だけ（文書以外の固定71件と、文書種別ごとに1件。
     * 件数は文書種別の数に依存させない。owner・分類・inventory は UNKNOWN）。privacy-admin は1件・未割当、privacy.* の
     * deny は管理者の2group・健康管理2group（V277、#1482）以外の既定4 groupに1件ずつ、role-admin は V241 で許可、menu は2件。prod 起動検査（{@code ProductionSecurityConfigurationValidator}）の
     * 不変条件に違反する group も0件であること。V197 の2種別は受領（INCOMING）として登録できること。V201 の状態の CHECK が4件あること。
     */
    private void assertNf07PrivacyFreshInstall(Statement st) throws Exception {
        for (String table : List.of("m_retention_policy", "t_legal_hold",
                "t_privacy_projection_state", "t_privacy_request", "t_privacy_request_subject_link",
                "t_privacy_action", "t_privacy_export_package")) {
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM " + table),
                    "NF07 F1表はfresh installで0件であること（法的な値をseedしない）: " + table);
        }
        assertEquals(71L, scalar(st, "SELECT COUNT(*) FROM m_pii_data_element WHERE tenant_id = 'default' "
                + "AND data_element_id NOT LIKE 'DOCUMENT:%'"),
                "catalog は文書以外が固定71件（V196 の27件と V198 の9件と V225 の CERTIFICATION_PII 1件と"
                        + "V262 の派遣の8表（#1210）と、V266〜V275 の22件（労働条件2・契約判断2・面談6・"
                        + "カレンダー3・健康基盤3・健診2・面接指導1・ストレスチェック3。V267 は DOCUMENT のみ）と、V298 の GL_ETAX_FORM_ROW 1件と、"
                        + "V301 の GL_LEDGER_SWITCH・GL_SWITCH_CHECK・GL_SWITCH_EVENT 3件。"
                        + "V203 が入れる2件は V211 が消す）");
        // V262（#1210）: 派遣の雇用条件・賃金・記録・説明の8表は provider 未登録・分類 UNKNOWN の構造行
        assertEquals(8L, scalar(st, "SELECT COUNT(*) FROM m_pii_data_element WHERE tenant_id = 'default' "
                + "AND storage_ref IN ('t_engineer_dispatch_employment', 't_dispatch_wage_monthly', "
                + "'t_compliance_complaint_history', 't_employment_stability_history', 't_training_history', "
                + "'t_career_consulting_history', 't_treatment_explanation_history', 't_training_enrollment') "
                + "AND storage_kind = 'DB_COLUMN' AND provider_id IS NULL AND subject_attribution = 'UNKNOWN'"),
                "V262 の派遣の8表の catalog 行");
        // V198: NF01 二者確認（B0）の7表と自由記述2列は provider 未登録・分類 UNKNOWN の構造行（保持期間は持たない）
        assertEquals(9L, scalar(st, "SELECT COUNT(*) FROM m_pii_data_element WHERE tenant_id = 'default' "
                + "AND data_element_id LIKE 'LIFECYCLE_DUAL_%' AND storage_kind = 'DB_COLUMN' AND provider_id IS NULL "
                + "AND subject_attribution = 'UNKNOWN' AND inventory_ref LIKE 'pii-inventory.md#DB-14%'"),
                "V198 の B0 catalog 行");
        assertEquals(2L, scalar(st, "SELECT COUNT(*) FROM m_pii_data_element WHERE tenant_id = 'default' "
                + "AND storage_ref IN ('t_lifecycle_dual_submission.business_comment', "
                + "'t_lifecycle_dual_confirmation.decision_comment')"), "自由記述の2列は別の data element");
        assertEquals(scalar(st, "SELECT COUNT(*) FROM m_document_type"), scalar(st, "SELECT COUNT(*) FROM "
                + "m_pii_data_element WHERE tenant_id = 'default' AND data_element_id LIKE 'DOCUMENT:%'"),
                "文書種別ごとに catalog 行が1件");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM m_document_type dt WHERE NOT EXISTS (SELECT 1 FROM "
                + "m_pii_data_element e WHERE e.tenant_id = 'default' AND e.data_element_id = CONCAT('DOCUMENT:', dt.code))"),
                "全文書種別に catalog 行がある");
        assertEquals(2L, scalar(st, "SELECT COUNT(*) FROM m_document_type WHERE code IN ('RESUME_INGESTION', 'IMPORT') "
                + "AND direction = 'INCOMING' AND deleted_flag = 0"), "V197 の文書種別");
        // V201（RB-NF07-HOLD）: request の status・channel・delivery_method と hold の hold_kind の CHECK（deploy-runbook §3.4）
        assertEquals(4L, scalar(st, "SELECT COUNT(*) FROM information_schema.table_constraints "
                + "WHERE constraint_schema = DATABASE() AND constraint_type = 'CHECK' AND constraint_name IN "
                + "('chk_privacy_request_status', 'chk_privacy_request_channel', 'chk_privacy_request_delivery_method', "
                + "'chk_legal_hold_kind')"), "V201 の状態の CHECK");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM m_pii_data_element WHERE tenant_id <> 'default' "
                + "OR owner_state <> 'UNKNOWN' OR data_class <> 'UNKNOWN' OR inventory_status <> 'UNKNOWN' "
                + "OR owner_ref IS NOT NULL"), "catalog は構造行だけ（法的な値をseedしない）");
        assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM m_permission_group WHERE group_key = 'privacy-admin'"));
        assertEquals(5L, scalar(st, "SELECT COUNT(*) FROM t_permission_group_action a JOIN m_permission_group g "
                + "ON g.id = a.group_id WHERE a.action_key = 'privacy.*' AND a.deny_flag = 1 "
                + "AND g.group_key NOT IN ('privacy-admin', 'role-admin')"),
                "管理者の2group・健康管理2group（V277、#1482）以外の既定5 group（gl-viewer を含む）に privacy.* の deny");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM t_permission_group_action a JOIN m_permission_group g "
                + "ON g.id = a.group_id WHERE a.action_key = 'privacy.*' AND a.deny_flag = 1 "
                + "AND g.group_key IN ('health-officer', 'stress-check-operator')"),
                "V277（#1482）: 健康管理2groupに不要な privacy.* の deny を残さない");
        assertEquals(2L, scalar(st, "SELECT COUNT(*) FROM t_permission_group_action a JOIN m_permission_group g "
                + "ON g.id = a.group_id WHERE g.group_key = 'privacy-admin' AND a.deny_flag = 0 "
                + "AND a.action_key IN ('*', 'privacy.*')"));
        assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM t_permission_group_action a JOIN m_permission_group g "
                + "ON g.id = a.group_id WHERE g.group_key = 'role-admin' AND a.action_key = 'privacy.*' "
                + "AND a.deny_flag = 0 AND a.deleted_flag = 0"), "V241: role-admin に privacy.* の明示許可");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM t_user_permission_group u JOIN m_permission_group g "
                + "ON g.id = u.group_id WHERE g.group_key = 'privacy-admin'"), "privacy-adminへ誰も割り当てない");
        assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM m_menu WHERE menu_key IN ('privacy-retention', 'privacy-dsar')"),
                "V191 の 2 つの menu のうち privacy-dsar は V222 で撤去した");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM m_permission_group g WHERE g.enabled = 1 "
                + "AND g.deleted_flag = 0 AND g.group_key NOT IN ('privacy-admin', 'role-admin') "
                + "AND EXISTS (SELECT 1 FROM t_permission_group_action a WHERE a.tenant_id = g.tenant_id "
                + "AND a.group_id = g.id AND a.action_key = '*' AND a.deny_flag = 0 AND a.deleted_flag = 0) "
                + "AND NOT EXISTS (SELECT 1 FROM t_permission_group_action d WHERE d.tenant_id = g.tenant_id "
                + "AND d.group_id = g.id AND d.action_key = 'privacy.*' AND d.deny_flag = 1 AND d.deleted_flag = 0)"),
                "prod起動検査のprivacy deny不変条件を満たすこと");
    }

    /** V206（ENT-AUTH-D）: 登録し直しの pending・回復コードの hash の鍵・第二要素の前の session の列（型・NULL 可否・既定値）。 */
    private void assertLoginSecondFactorColumns(Statement st) throws Exception {
        assertEquals(List.of("t_mfa_recovery_code|hash_key_version|varchar(64)|YES|NULL",
                        "t_user_mfa|enrollment_origin|varchar(20)|YES|NULL",
                        "t_user_mfa|enrollment_origin_at|datetime|YES|NULL",
                        "t_user_mfa|pending_created_at|datetime|YES|NULL",
                        "t_user_mfa|pending_key_version|varchar(64)|YES|NULL",
                        "t_user_mfa|pending_totp_secret|varchar(1024)|YES|NULL",
                        "t_user_session|second_factor_pending|tinyint|NO|0"),
                rows(st, "SELECT CONCAT_WS('|', table_name, column_name, column_type, is_nullable, "
                        + "COALESCE(column_default, 'NULL')) FROM information_schema.columns "
                        + "WHERE table_schema = DATABASE() AND ((table_name = 't_user_mfa' AND (column_name LIKE 'pending%' OR column_name LIKE 'enrollment%')) "
                        + "OR (table_name = 't_mfa_recovery_code' AND column_name = 'hash_key_version') "
                        + "OR (table_name = 't_user_session' AND column_name = 'second_factor_pending')) "
                        + "ORDER BY table_name, column_name"), "V206 の列");
    }

    /** V212（ENT-AUTH-E）: 設定コード・節流・知っている送信元・口座の安全の記録の4表（空・unique）と、第二要素の長い窓の列。 */
    private void assertLocalAccountLifecycle(Statement st) throws Exception {
        for (String table : List.of("t_user_activation", "t_login_throttle", "t_login_known_source", "t_account_security_event")) {
            assertEquals(List.of("0"), rows(st, "SELECT COUNT(*) FROM " + table), table);
        }
        assertEquals(List.of("uk_login_known_source|tenant_id,user_id,source_hash",
                        "uk_login_throttle_scope|tenant_id,kind,account_hash,source_hash",
                        "uk_user_activation_active|tenant_id,user_id,active_purpose", "uk_user_activation_code|code_hash"),
                rows(st, "SELECT CONCAT(index_name, '|', GROUP_CONCAT(column_name ORDER BY seq_in_index)) "
                        + "FROM information_schema.statistics WHERE table_schema = DATABASE() AND index_name LIKE 'uk\\_%' "
                        + "AND table_name IN ('t_user_activation', 't_login_throttle', 't_login_known_source') "
                        + "GROUP BY index_name ORDER BY index_name"), "V212 の unique");
        assertEquals(List.of("int|NO|0"), rows(st, "SELECT CONCAT_WS('|', column_type, is_nullable, column_default) "
                + "FROM information_schema.columns WHERE table_schema = DATABASE() AND table_name = 't_user_mfa' "
                + "AND column_name = 'device_generation'"), "V212 の端末の cookie の版");
        assertEquals(List.of("long_failed_count|int|NO|0", "long_window_started_at|datetime|YES|NULL"),
                rows(st, "SELECT CONCAT_WS('|', column_name, column_type, is_nullable, COALESCE(column_default, 'NULL')) "
                        + "FROM information_schema.columns WHERE table_schema = DATABASE() "
                        + "AND table_name = 't_mfa_attempt_guard' AND column_name LIKE 'long%' ORDER BY column_name"), "V212 の列");
    }

    /**
     * V203（FE-A01）・V204（ENT-FE-C1。開放状態と設定を作り直す）・V211（ENT-FE-C4。署名と申請の5表を消す）の後に、機能の開放の4表が空で
     * 残り、生成列と FK が無く、追記専用の履歴に UPDATE・DELETE の trigger が各1件あり、列は DEFAULT に CURRENT_TIMESTAMP を持たない。
     * menu は管理者だけに付き、署名の data element の catalog 行は残らない。全体の trigger 件数は deploy-runbook §1.2・§3.4 の93件
     * （{@code DeployRunbookMigrationCountTest} が migration から数えた値と照合する）。CHECK・trigger の拒否の負例と、V211 の前の行の
     * 扱いは {@code FeatureEnablementSchemaMySqlTest}（mysql shard）が確かめる。
     */
    private void assertFeatureEnablementFreshInstall(Statement st) throws Exception {
        List<String> tables = List.of("t_feature_enablement_event", "t_feature_enablement_generation",
                "t_feature_enablement_setting", "t_feature_enablement_state");
        for (String table : tables) {
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM " + table), "機能の開放の表は空で作られる: " + table);
        }
        assertEquals(tables, rows(st, "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() "
                + "AND table_name LIKE 't\\_feature\\_%' ORDER BY table_name"), "残る4表");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
                + "AND table_name LIKE 't\\_feature\\_%' AND extra LIKE '%GENERATED%'"), "生成列は残らない");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
                + "AND table_name LIKE 't\\_feature\\_%' AND UPPER(COALESCE(column_default, '')) LIKE '%CURRENT_TIMESTAMP%'"),
                "時刻の列は DEFAULT に CURRENT_TIMESTAMP を使わない");
        assertEquals(List.of("t_feature_enablement_event|DELETE", "t_feature_enablement_event|UPDATE"),
                // event_manipulation は ENUM('INSERT','UPDATE','DELETE') で、そのまま ORDER BY すると定義の順
                // （UPDATE が DELETE の前）になる。文字列として並べ、期待の列（字母順）と比べる。
                rows(st, "SELECT CONCAT_WS('|', event_object_table, event_manipulation) FROM information_schema.triggers "
                        + "WHERE trigger_schema = DATABASE() AND event_object_table LIKE 't\\_feature\\_%' "
                        + "AND action_timing = 'BEFORE' ORDER BY event_object_table, CAST(event_manipulation AS CHAR)"),
                "追記専用の履歴の BEFORE UPDATE・DELETE の trigger");
        assertEquals(93L, scalar(st, "SELECT COUNT(*) FROM information_schema.triggers WHERE trigger_schema = DATABASE()"),
                "trigger の総数（deploy-runbook §1.2・§3.4。V283〜V285 の8件、V294 の2件、V295 の2件、V296 の2件、V300 の4件、V301 の2件を含む）");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM information_schema.referential_constraints "
                + "WHERE constraint_schema = DATABASE() AND table_name LIKE 't\\_feature\\_%'"), "機能の開放の表は FK を持たない");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
                + "AND table_name IN ('t_feature_enablement_state', 't_feature_enablement_setting') "
                + "AND column_name IN ('open_request_id', 'approved_by', 'request_id', 'requested_by', 'approved_at')"),
                "V204: 申請者と承認者の列を持たない");
        // 画面「機能の開放」は V223 で撤去した（表は残す）。最新版では menu と、その role の割当ても残らない。
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM m_menu WHERE menu_key = 'feature-enablement'"),
                "V223: 画面の menu は残らない");
        assertEquals(List.of(), rows(st, "SELECT r.role FROM t_role_menu r JOIN m_menu m ON m.id = r.menu_id "
                + "WHERE m.menu_key = 'feature-enablement' ORDER BY r.role"), "V223: menu の role の割当ても残らない");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM t_permission_group_action WHERE action_key LIKE 'feature-enablement%'"),
                "権限 group の action は足さない");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM m_pii_data_element WHERE data_element_id IN "
                + "('FEATURE_SIGN_OFF_SIGNER_NAME', 'FEATURE_SIGN_OFF_DOCUMENT')"), "V211: 署名の data element は残らない");
        assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM information_schema.check_constraints WHERE constraint_schema = "
                + "DATABASE() AND constraint_name = 'ck_fe_state_fingerprint'"), "V211: NF05 の指紋の CHECK");
    }

    /**
     * V202（RB-QUIESCE BWQ-001）: backup の書込み静止の信号表3表が空で作られ、有効枠 {@code active_slot} が STORED の生成列で
     * 一意索引を持つこと。負例: 有効な要求の2件目は一意索引で拒否され、{@code active_slot} へ値を書く INSERT・UPDATE は
     * 拒否され（error 3105）、REQUESTED で {@code active_slot} が NULL の行は作れず、RELEASED にすると次の要求を登録でき、
     * CHECK の外の状態・理由の値は拒否される（error 3819）。最後に入れた行を消す（後の schema fingerprint は行を見ない）。
     */
    private void assertBackupQuiesceSignalTables(Statement st) throws Exception {
        for (String table : List.of("sys_backup_quiesce_request", "sys_backup_quiesce_instance", "sys_backup_quiesce_ack")) {
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM " + table), "V202 の信号表は空で作られる: " + table);
        }
        assertEquals("STORED GENERATED", queryString(st, "SELECT extra FROM information_schema.columns "
                + "WHERE table_schema = DATABASE() AND table_name = 'sys_backup_quiesce_request' "
                + "AND column_name = 'active_slot'"), "active_slot は STORED の生成列");
        String generation = queryString(st, "SELECT generation_expression FROM information_schema.columns "
                + "WHERE table_schema = DATABASE() AND table_name = 'sys_backup_quiesce_request' "
                + "AND column_name = 'active_slot'");
        // 生成式の文字列の introducer は DDL の接続の文字集合で決まる。本番の job の接続（characterEncoding=utf-8）では
        // utf8mb4 になり、mysqldump（SET NAMES utf8mb4）からの復元でも同じ形に戻るため、復元の検証の schema fingerprint
        // （G-04）が一致する。latin1 の接続で作ると復元後に変わり、検証が FAILED_VALIDATION になる（design §19）
        assertTrue(generation.contains("_utf8mb4") && !generation.contains("_latin1"),
                "本番の job の接続で作った active_slot の生成式の introducer は utf8mb4: " + generation);
        assertEquals(0L, scalar(st, "SELECT non_unique FROM information_schema.statistics WHERE table_schema = DATABASE() "
                + "AND table_name = 'sys_backup_quiesce_request' AND index_name = 'uk_bq_request_active'"));
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
                + "AND table_name LIKE 'sys\\_backup\\_quiesce\\_%' AND column_default IS NOT NULL"),
                "信号表の列は DEFAULT を持たない（CURRENT_TIMESTAMP を使わない）");
        assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema = DATABASE() "
                + "AND table_name LIKE 'sys\\_backup\\_quiesce\\_%' AND column_name = 'tenant_id'"), "tenant 列を持たない");

        try {
            st.executeUpdate(quiesceRequest("00000000000000000000000000000001", "ONLINE", "CHECKPOINT", "REQUESTED"));
            assertEquals(1L, scalar(st, "SELECT active_slot FROM sys_backup_quiesce_request "
                    + "WHERE request_token = '00000000000000000000000000000001'"), "REQUESTED の行の active_slot は 1");
            assertSqlError(1062, () -> st.executeUpdate(
                    quiesceRequest("00000000000000000000000000000002", "ONLINE", "FULL", "REQUESTED")),
                    "有効な要求の2件目は uk_bq_request_active で拒否される");
            assertSqlError(3105, () -> st.executeUpdate("INSERT INTO sys_backup_quiesce_request (request_token, mode, "
                    + "job_kind, status, active_slot, lease_seconds, requested_by, protocol_version, requested_at, "
                    + "lease_expires_at) VALUES ('00000000000000000000000000000003', 'ONLINE', 'FULL', 'RELEASED', 1, 60, "
                    + "'fresh-install-test', 1, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))"), "active_slot へ値を書く INSERT");
            assertSqlError(3105, () -> st.executeUpdate("INSERT INTO sys_backup_quiesce_request (request_token, mode, "
                    + "job_kind, status, active_slot, lease_seconds, requested_by, protocol_version, requested_at, "
                    + "lease_expires_at) VALUES ('00000000000000000000000000000004', 'ONLINE', 'FULL', 'REQUESTED', NULL, "
                    + "60, 'fresh-install-test', 1, UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))"),
                    "REQUESTED で active_slot が NULL の行は作れない");
            assertSqlError(3105, () -> st.executeUpdate("UPDATE sys_backup_quiesce_request SET active_slot = NULL"),
                    "active_slot へ値を書く UPDATE");
            st.executeUpdate("UPDATE sys_backup_quiesce_request SET status = 'RELEASED', released_at = UTC_TIMESTAMP(6), "
                    + "release_reason = 'COMPLETED' WHERE request_token = '00000000000000000000000000000001'");
            assertEquals(1, st.executeUpdate(
                    quiesceRequest("00000000000000000000000000000005", "APP_STOPPED", "FULL", "REQUESTED")),
                    "RELEASED にすると次の要求を登録できる");
            assertEquals(1L, scalar(st, "SELECT COUNT(*) FROM sys_backup_quiesce_request WHERE active_slot = 1"));

            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate(
                    quiesceRequest("00000000000000000000000000000006", "ONLINE", "FULL", "PENDING")),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_request_status");
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate(
                    quiesceRequest("00000000000000000000000000000007", "OFFLINE", "FULL", "RELEASED")),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_request_mode");
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate(
                    quiesceRequest("00000000000000000000000000000008", "ONLINE", "DIFF", "RELEASED")),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_request_kind");
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate("UPDATE sys_backup_quiesce_request "
                    + "SET release_reason = 'MANUAL' WHERE request_token = '00000000000000000000000000000001'"),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_request_reason");

            st.executeUpdate(quiesceInstance("00000000-0000-4000-8000-000000000001", "STARTING", "UNARMED"));
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate(
                    quiesceInstance("00000000-0000-4000-8000-000000000002", "LOST", "OPEN")),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_instance_status");
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate(
                    quiesceInstance("00000000-0000-4000-8000-000000000003", "RUNNING", "PAUSED")),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_instance_gate");

            long requestId = scalar(st, "SELECT id FROM sys_backup_quiesce_request "
                    + "WHERE request_token = '00000000000000000000000000000005'");
            st.executeUpdate(quiesceAck(requestId, "QUIESCED", "PAUSED", "NULL", "NULL"));
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate("UPDATE sys_backup_quiesce_ack "
                    + "SET state = 'OPENED' WHERE request_id = " + requestId),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_ack_state");
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate("UPDATE sys_backup_quiesce_ack "
                    + "SET scheduler_state = 'RUNNING' WHERE request_id = " + requestId),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_ack_scheduler");
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate("UPDATE sys_backup_quiesce_ack "
                    + "SET refuse_reason = 'BUSY' WHERE request_id = " + requestId),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_ack_refuse");
            MySqlConstraintRejections.assertRejectedBy(() -> st.executeUpdate("UPDATE sys_backup_quiesce_ack "
                    + "SET resume_reason = 'MANUAL' WHERE request_id = " + requestId),
                    MySqlConstraintRejections.CHECK_VIOLATION, "ck_bq_ack_resume");
            st.executeUpdate("DELETE FROM sys_backup_quiesce_request WHERE id = " + requestId);
            assertEquals(0L, scalar(st, "SELECT COUNT(*) FROM sys_backup_quiesce_ack"), "要求の削除で ack も消える（CASCADE）");
        } finally {
            st.executeUpdate("DELETE FROM sys_backup_quiesce_ack");
            st.executeUpdate("DELETE FROM sys_backup_quiesce_instance");
            st.executeUpdate("DELETE FROM sys_backup_quiesce_request");
        }
    }

    private static String quiesceRequest(String token, String mode, String jobKind, String status) {
        return "INSERT INTO sys_backup_quiesce_request (request_token, mode, job_kind, status, lease_seconds, requested_by, "
                + "protocol_version, requested_at, lease_expires_at) VALUES ('" + token + "', '" + mode + "', '" + jobKind
                + "', '" + status + "', 60, 'fresh-install-test', 1, UTC_TIMESTAMP(6), "
                + "TIMESTAMPADD(SECOND, 60, UTC_TIMESTAMP(6)))";
    }

    private static String quiesceInstance(String instanceId, String status, String gateState) {
        return "INSERT INTO sys_backup_quiesce_instance (instance_id, host_name, db_client_host, db_connection_id, "
                + "app_commit, protocol_version, poll_interval_ms, heartbeat_interval_ms, fence_after_ms, "
                + "max_hold_checkpoint_ms, max_hold_full_ms, scheduling_enabled, status, gate_state, started_at, "
                + "last_beat_at) VALUES ('" + instanceId + "', 'fresh-install-host', '10.0.0.1', 1, 'unknown', 1, 1000, "
                + "5000, 20000, 300000, 3600000, 0, '" + status + "', '" + gateState + "', UTC_TIMESTAMP(6), "
                + "UTC_TIMESTAMP(6))";
    }

    private static String quiesceAck(long requestId, String state, String schedulerState, String refuseReason,
                                     String resumeReason) {
        return "INSERT INTO sys_backup_quiesce_ack (request_id, instance_id, state, scheduler_state, drain_millis, "
                + "hold_until, observed_app_hosts, observed_at, refuse_reason, acked_at, resume_reason) VALUES ("
                + requestId + ", '00000000-0000-4000-8000-000000000001', '" + state + "', '" + schedulerState
                + "', 0, UTC_TIMESTAMP(6), '10.0.0.1=1', UTC_TIMESTAMP(6), " + refuseReason + ", UTC_TIMESTAMP(6), "
                + resumeReason + ")";
    }

    /** JDBC の文が、指定した MySQL の error code で拒否されることを確かめる。 */
    private static void assertSqlError(int errorCode, SqlAction action, String message) {
        SQLException failure = assertThrows(SQLException.class, action::run, message);
        assertEquals(errorCode, failure.getErrorCode(), message + ": " + failure.getMessage());
    }

    @FunctionalInterface
    private interface SqlAction {
        void run() throws SQLException;
    }

    // ---------------------------------------------------------------------
    // 本番jobと同じFlyway設定
    // ---------------------------------------------------------------------

    /** job設定（ops/flyway/flyway-prod.conf）に、環境変数で渡す値（接続情報・初期管理者hash）だけを足す。 */
    private static FluentConfiguration job(String url, String adminHash) {
        return ProductionFlywayJobConfig.configure(url, MYSQL.getUsername(), MYSQL.getPassword(), adminHash);
    }

    /** 本testで使う乱数の初期パスワード（PasswordPolicyValidatorの英字・数字を含む）。 */
    private static String randomPassword() {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        return "Init1" + Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    // ---------------------------------------------------------------------
    // JDBC helper
    // ---------------------------------------------------------------------

    /**
     * containerのDBへ、application.yml の既定DB_URLと同じ接続parameterを付けたURL。
     * 本番のjobでは FLYWAY_URL に同じparameterを付ける（deploy-runbook.md）。
     */
    private static String jdbcUrl(String database) {
        String base = MYSQL.getJdbcUrl().replaceFirst("/[^/?]+(\\?|$)", "/" + database + "$1");
        String query = datasourceUrlQuery();
        if (query.isEmpty()) {
            return base;
        }
        return base + (base.contains("?") ? "&" : "?") + query;
    }

    private static String datasourceUrlQuery() {
        YamlPropertiesFactoryBean factory = new YamlPropertiesFactoryBean();
        factory.setResources(new ClassPathResource("application.yml"));
        Properties properties = factory.getObject();
        assertTrue(properties != null, "application.yml を読み込めること");
        String datasourceUrl = String.valueOf(properties.get("spring.datasource.url"));
        int query = datasourceUrl.indexOf('?');
        return query < 0 ? "" : datasourceUrl.substring(query + 1).replaceAll("}$", "");
    }

    /** 同じcontainerへ空のDBを作り、そのURLを返す。 */
    private static String createDatabase(String database) throws SQLException {
        try (Connection root = connect(jdbcUrl(MYSQL.getDatabaseName())); Statement st = root.createStatement()) {
            st.execute("DROP DATABASE IF EXISTS `" + database + "`");
            st.execute("CREATE DATABASE `" + database + "`");
        }
        return jdbcUrl(database);
    }

    private static DriverManagerDataSource dataSource(String url) {
        return new DriverManagerDataSource(url, MYSQL.getUsername(), MYSQL.getPassword());
    }

    private static Connection connect(String url) throws SQLException {
        return DriverManager.getConnection(url, MYSQL.getUsername(), MYSQL.getPassword());
    }

    private static String causeChainMessages(Throwable failure) {
        StringBuilder messages = new StringBuilder();
        for (Throwable current = failure; current != null; current = current.getCause()) {
            messages.append(current.getMessage()).append('\n');
            if (current.getCause() == current) {
                break;
            }
        }
        return messages.toString();
    }

    private static Set<String> versionedSqlVersionsOnClasspath() throws Exception {
        Set<String> versions = new TreeSet<>();
        for (Resource resource : new PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/migration/V*.sql")) {
            Matcher matcher = VERSIONED_SQL.matcher(String.valueOf(resource.getFilename()));
            if (matcher.matches()) {
                versions.add(MigrationVersion.fromVersion(matcher.group(1).replace('_', '.')).getVersion());
            }
        }
        return versions;
    }

    private static List<String> history(Statement st) throws Exception {
        return rows(st, "SELECT CONCAT_WS('|', installed_rank, COALESCE(version, '<R>'), description, type, "
                + "script, COALESCE(checksum, '<null>'), success) FROM flyway_schema_history "
                + "ORDER BY installed_rank");
    }

    /** 列・索引・制約・CHECK・routine・triggerの定義を順序付きで列挙する（統計値は含めない）。 */
    private static List<String> schemaFingerprint(Statement st) throws Exception {
        List<String> fingerprint = new ArrayList<>();
        fingerprint.addAll(prefixed("table", rows(st, "SELECT CONCAT_WS('|', table_name, table_type) "
                + "FROM information_schema.tables WHERE table_schema = DATABASE() ORDER BY table_name")));
        fingerprint.addAll(prefixed("column", rows(st, "SELECT CONCAT_WS('|', table_name, column_name, "
                + "ordinal_position, column_type, is_nullable, COALESCE(column_default, '<null>'), extra, "
                + "COALESCE(character_set_name, ''), COALESCE(collation_name, ''), "
                + "COALESCE(generation_expression, '')) FROM information_schema.columns "
                + "WHERE table_schema = DATABASE() ORDER BY table_name, ordinal_position")));
        fingerprint.addAll(prefixed("index", rows(st, "SELECT CONCAT_WS('|', table_name, index_name, "
                + "seq_in_index, COALESCE(column_name, ''), non_unique, COALESCE(sub_part, -1), "
                + "COALESCE(expression, '')) FROM information_schema.statistics "
                + "WHERE table_schema = DATABASE() ORDER BY table_name, index_name, seq_in_index")));
        fingerprint.addAll(prefixed("constraint", rows(st, "SELECT CONCAT_WS('|', table_name, constraint_name, "
                + "constraint_type) FROM information_schema.table_constraints "
                + "WHERE table_schema = DATABASE() ORDER BY table_name, constraint_name, constraint_type")));
        fingerprint.addAll(prefixed("check", rows(st, "SELECT CONCAT_WS('|', constraint_name, check_clause) "
                + "FROM information_schema.check_constraints WHERE constraint_schema = DATABASE() "
                + "ORDER BY constraint_name")));
        fingerprint.addAll(prefixed("routine", rows(st, "SELECT CONCAT_WS('|', routine_name, routine_type) "
                + "FROM information_schema.routines WHERE routine_schema = DATABASE() ORDER BY routine_name")));
        fingerprint.addAll(prefixed("trigger", rows(st, "SELECT CONCAT_WS('|', trigger_name, "
                + "event_object_table, action_timing, event_manipulation) FROM information_schema.triggers "
                + "WHERE trigger_schema = DATABASE() ORDER BY trigger_name")));
        assertFalse(fingerprint.isEmpty(), "schema fingerprintを取得できること");
        return fingerprint;
    }

    private static List<String> prefixed(String kind, List<String> values) {
        return values.stream().map(value -> kind + ":" + value).toList();
    }

    private static String adminPassword(Statement st) throws Exception {
        return queryString(st, "SELECT password FROM sys_user WHERE username = 'admin'");
    }

    private static long scalar(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            assertTrue(rs.next(), "結果行が必要: " + sql);
            return rs.getLong(1);
        }
    }

    private static String queryString(Statement st, String sql) throws Exception {
        try (ResultSet rs = st.executeQuery(sql)) {
            assertTrue(rs.next(), "結果行が必要: " + sql);
            return rs.getString(1);
        }
    }

    private static List<String> rows(Statement st, String sql) throws Exception {
        List<String> values = new ArrayList<>();
        try (ResultSet rs = st.executeQuery(sql)) {
            ResultSetMetaData meta = rs.getMetaData();
            assertEquals(1, meta.getColumnCount(), "単一列のqueryであること: " + sql);
            while (rs.next()) {
                values.add(rs.getString(1));
            }
        }
        return values;
    }
}
