package com.ses.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.flyway.FlywayMigrationStrategy;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.AdditionalAnswers.delegatesTo;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 本番の起動時schema guard（{@link ProductionSchemaVersionGuard}）と、prodでの起動時migrate拒否
 * （{@link ProductionSchemaGuardConfiguration}）をDocker・MySQL無しで検証する。
 *
 * <p>判定規則は合成した状態で、Flywayの状態解決はH2上の最小migration（{@code schema-guard-test/}）で確認する。
 * 実MySQLへのfresh install後にguardが通ることは {@code FlywayProdFreshInstallMySqlTest}、
 * 期待versionが {@code LatestMigrationVersion.LATEST} と一致することは {@code MigrationScriptIntegrityTest} が見る。
 */
class ProductionSchemaVersionGuardTest {

    private static final String BASE = "classpath:schema-guard-test/base";
    private static final String NEXT = "classpath:schema-guard-test/next";
    private static final String REPEATABLE = "classpath:schema-guard-test/repeatable";

    // ---------------------------------------------------------------- 判定規則（合成状態）

    @Test
    void 全versionedが成功しartifactの最新と一致すれば起動してよい() {
        ProductionSchemaVersionGuard.Result result = ProductionSchemaVersionGuard.evaluate(List.of(
                entry("1", MigrationState.SUCCESS),
                entry("74.3", MigrationState.SUCCESS),
                entry("203", MigrationState.SUCCESS),
                // placeholderを置換しないためchecksumが合わないRepeatable（初期管理者hash）は
                // 「適用済み行 OUTDATED + 解決済み行 PENDING」になる。同じscriptの成功適用があるので照合しない
                repeatable("R__update_admin_password_bcrypt.sql", MigrationState.OUTDATED),
                repeatable("R__update_admin_password_bcrypt.sql", MigrationState.PENDING),
                repeatable("R__remove_v2_sample_data.sql", MigrationState.SUCCESS),
                // 再適用で古くなった適用行（SUPERSEDED）が残っていても成功適用として扱う
                repeatable("R__crm_contact_reconciliation.sql", MigrationState.SUPERSEDED),
                repeatable("R__crm_contact_reconciliation.sql", MigrationState.SUCCESS)));

        assertThat(result.ok()).as(result.problems().toString()).isTrue();
        assertThat(result.expectedVersion()).isEqualTo("203");
        assertThat(result.appliedVersion()).isEqualTo("203");
    }

    /**
     * D1 review P2-2: 以前は「未適用（PENDING）のRepeatable」を一律に見逃して起動を許していた（旧版の本testは
     * {@code entry(null, PENDING)} を通過扱いにしていた）。同じscriptの成功適用が無いRepeatableは、jobの
     * locations漏れ（{@code db/migration-prod} を落とした）やjob未実行を意味するため起動を止める。
     */
    @Test
    void 一度も適用されていないRepeatableがあれば起動しない() {
        ProductionSchemaVersionGuard.Result result = ProductionSchemaVersionGuard.evaluate(List.of(
                entry("1", MigrationState.SUCCESS),
                entry("203", MigrationState.SUCCESS),
                repeatable("R__crm_contact_reconciliation.sql", MigrationState.SUCCESS),
                repeatable("R__remove_v2_sample_data.sql", MigrationState.PENDING),
                repeatable("R__update_admin_password_bcrypt.sql", MigrationState.PENDING)));

        assertThat(result.ok()).isFalse();
        assertThat(result.problems()).hasSize(2);
        assertThat(result.problems()).allMatch(problem -> problem.contains("一度も適用されていません"));
        assertThat(result.message()).contains("R__remove_v2_sample_data.sql").contains("R__update_admin_password_bcrypt.sql");

        // 別scriptの成功適用では見逃さない（script名で対応させる）
        assertThat(ProductionSchemaVersionGuard.evaluate(List.of(
                entry("203", MigrationState.SUCCESS),
                repeatable("R__crm_contact_reconciliation.sql", MigrationState.OUTDATED),
                repeatable("R__remove_v2_sample_data.sql", MigrationState.PENDING))).ok()).isFalse();
        // 失敗した適用行は成功適用として数えない
        assertThat(ProductionSchemaVersionGuard.evaluate(List.of(
                entry("203", MigrationState.SUCCESS),
                repeatable("R__update_admin_password_bcrypt.sql", MigrationState.FAILED),
                repeatable("R__update_admin_password_bcrypt.sql", MigrationState.PENDING))).problems())
                .anyMatch(problem -> problem.contains("一度も適用されていません"));
    }

    @Test
    void 未適用のversionedがあれば起動しない() {
        ProductionSchemaVersionGuard.Result result = ProductionSchemaVersionGuard.evaluate(List.of(
                entry("202", MigrationState.SUCCESS),
                entry("203", MigrationState.PENDING)));

        assertThat(result.ok()).isFalse();
        assertThat(result.problems()).anyMatch(problem -> problem.contains("未適用") && problem.contains("V203"));
        assertThat(result.message()).contains("V203").contains("V202").contains("移行用のimageの migrate");
    }

    @Test
    void 失敗したmigrationが残っていれば起動しない() {
        assertThat(ProductionSchemaVersionGuard.evaluate(List.of(
                entry("202", MigrationState.SUCCESS),
                entry("203", MigrationState.FAILED))).problems())
                .anyMatch(problem -> problem.contains("失敗") && problem.contains("V203"));
        // Repeatableの失敗（例: 初期管理者hashの検査）も止める
        assertThat(ProductionSchemaVersionGuard.evaluate(List.of(
                entry("203", MigrationState.SUCCESS),
                entry(null, MigrationState.FAILED))).ok()).isFalse();
    }

    /** 企業の IT が読む文。移行用の image を指し、repository の中の手順（Maven の job・文書の path）を書かない（ENT-AWS-P2）。 */
    @Test
    void 起動を止める文は移行用のimageを指し内部の手順を書かない() throws Exception {
        ProductionSchemaVersionGuard.Result result = ProductionSchemaVersionGuard.evaluate(List.of(
                new ProductionSchemaVersionGuard.Entry("1", MigrationState.PENDING, "V1__x.sql"),
                new ProductionSchemaVersionGuard.Entry(null, MigrationState.PENDING, "R__x.sql")));

        assertThat(result.message()).contains("移行用のimageの migrate を実行し").contains("移行用のimageの migrate が未実行")
                .doesNotContain(".kiro", "runbook", "mvn", "Flyway job");
        for (String name : List.of("ProductionSchemaVersionGuard", "ProductionSchemaGuardConfiguration")) {
            String code = java.nio.file.Files.readString(java.nio.file.Path.of("src/main/java/com/ses/config/" + name + ".java"))
                    .replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
            assertThat(code).as("log と例外の文（注釈を除く）").doesNotContain(".kiro", "runbook", "mvn ", "専用Flyway job");
        }
    }

    @Test
    void artifactに無いmigrationが適用済みなら起動しない() {
        ProductionSchemaVersionGuard.Result future = ProductionSchemaVersionGuard.evaluate(List.of(
                entry("203", MigrationState.SUCCESS),
                entry("204", MigrationState.FUTURE_SUCCESS)));
        assertThat(future.ok()).isFalse();
        assertThat(future.problems()).anyMatch(problem -> problem.contains("artifactに無い"));
        assertThat(future.appliedVersion()).isEqualTo("204");

        assertThat(ProductionSchemaVersionGuard.evaluate(List.of(
                entry("202", MigrationState.MISSING_SUCCESS),
                entry("203", MigrationState.SUCCESS))).ok()).isFalse();
    }

    @Test
    void 適用履歴が無ければjob未実行として起動しない() {
        ProductionSchemaVersionGuard.Result result = ProductionSchemaVersionGuard.evaluate(List.of(
                entry("1", MigrationState.PENDING),
                entry("203", MigrationState.PENDING)));

        assertThat(result.ok()).isFalse();
        assertThat(result.problems().get(0)).contains("適用履歴がありません");
        assertThat(result.appliedVersion()).isNull();
    }

    @Test
    void 起動失敗messageは問題の列挙を上限で打ち切る() {
        List<ProductionSchemaVersionGuard.Entry> entries = new java.util.ArrayList<>();
        for (int i = 1; i <= 30; i++) {
            entries.add(entry(String.valueOf(i), MigrationState.PENDING));
        }
        String message = ProductionSchemaVersionGuard.evaluate(entries).message();

        assertThat(message).contains("ほか");
        assertThat(message).doesNotContain("V30（");
    }

    // ---------------------------------------------------------------- Flywayの状態解決（H2）

    @Test
    void H2上で適用済みと一致すれば最新versionを返しplaceholder付きRepeatableは照合しない() {
        DataSource dataSource = h2();
        migrate(dataSource, BASE);

        String latest = new ProductionSchemaVersionGuard(dataSource, List.of(BASE), false).verify();

        assertThat(latest).isEqualTo("1");
    }

    /**
     * 移行用のimageのDBの変更が途中で終わった印があれば、履歴の行が一致していても起動しない（最初の変更の途中で強制終了すると、履歴の行は
     * 変わらない）。全ての適用が終わった印・印の無いcomment・読めない時では止めない。
     */
    @Test
    void 変更が途中の印があれば履歴が一致していても起動を止める() throws Exception {
        DataSource dataSource = h2();
        migrate(dataSource, BASE);
        for (String comment : List.of("SES_MIGRATOR|upgrade|APPLYING|1|2|", "SES_MIGRATOR|fresh|APPLYING||1|元の注記", "SES_MIGRATOR|broken")) {
            assertThatThrownBy(() -> new ProductionSchemaVersionGuard(commented(dataSource, comment), List.of(BASE), false).verify())
                    .as(comment).isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("DBの更新が途中で終わっているため起動を中止します").hasMessageContaining("移行用のimageの手順書")
                    .hasMessageContaining("migrateも再実行しないで").hasMessageNotContaining("runbook");
        }
        for (String comment : new String[]{"SES_MIGRATOR|upgrade|APPLIED|1|1|", "運用の注記", ""}) {
            assertThat(new ProductionSchemaVersionGuard(commented(dataSource, comment), List.of(BASE), false).verify()).as(comment).isEqualTo("1");
        }
        assertThat(new ProductionSchemaVersionGuard(commented(dataSource, null), List.of(BASE), false).verify()).as("読めない").isEqualTo("1");
    }

    /** 履歴表のcommentだけを差し替えたDataSource（H2にはMySQLの表のcommentの列が無い。nullは読めない）。 */
    private static DataSource commented(DataSource real, String comment) throws Exception {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenAnswer(call -> {
            Connection connection = mock(Connection.class, delegatesTo(real.getConnection()));
            PreparedStatement statement = mock(PreparedStatement.class);
            ResultSet row = mock(ResultSet.class);
            if (comment == null) {
                when(statement.executeQuery()).thenThrow(new SQLException("unreadable"));
            } else {
                when(statement.executeQuery()).thenReturn(row);
            }
            when(row.next()).thenReturn(true);
            when(row.getString(1)).thenReturn(comment);
            doReturn(statement).when(connection).prepareStatement(contains("table_comment"));
            return connection;
        });
        return dataSource;
    }

    @Test
    void H2上でartifactの新しいmigrationが未適用なら起動を止める() {
        DataSource dataSource = h2();
        migrate(dataSource, BASE);

        assertThatThrownBy(() -> new ProductionSchemaVersionGuard(dataSource, List.of(BASE, NEXT), false).verify())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("未適用")
                .hasMessageContaining("V2");
    }

    @Test
    void H2上でDBがartifactより新しければ起動を止める() {
        DataSource dataSource = h2();
        migrate(dataSource, BASE, NEXT);

        assertThatThrownBy(() -> new ProductionSchemaVersionGuard(dataSource, List.of(BASE), false).verify())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("artifactに無い");
    }

    @Test
    void H2上で一度も適用されていないRepeatableがartifactにあれば起動を止める() {
        DataSource dataSource = h2();
        // jobがRepeatableのlocationを落として実行した状態（versionedは全て適用済み）
        migrate(dataSource, BASE);

        assertThatThrownBy(() -> new ProductionSchemaVersionGuard(dataSource, List.of(BASE, REPEATABLE), false).verify())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("一度も適用されていません")
                .hasMessageContaining("R__guard_never_applied.sql");
    }

    @Test
    void H2上で空DBならjob未実行として起動を止める() {
        assertThatThrownBy(() -> new ProductionSchemaVersionGuard(h2(), List.of(BASE), false).verify())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("適用履歴がありません");
    }

    // ---------------------------------------------------------------- prod profileでの登録

    @Test
    void prod_profileでは未migrateのDBに対して起動を止める() {
        DataSource dataSource = h2();
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
                .withBean(DataSource.class, () -> dataSource)
                .withPropertyValues("spring.flyway.locations=" + BASE)
                .withUserConfiguration(ProductionSchemaGuardConfiguration.class)
                .run(context -> {
                    assertThat(context).hasFailed();
                    // SmartInitializingSingletonの例外は包まれずに届くが、包まれても判定できるようstack traceで見る
                    assertThat(context.getStartupFailure())
                            .hasStackTraceContaining("[schema guard]")
                            .hasStackTraceContaining("適用履歴がありません");
                });
    }

    @Test
    void prod_profileでは適用済みDBなら起動しmigrate戦略は常に拒否する() {
        DataSource dataSource = h2();
        migrate(dataSource, BASE);
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("prod"))
                .withBean(DataSource.class, () -> dataSource)
                .withPropertyValues("spring.flyway.locations=" + BASE)
                .withUserConfiguration(ProductionSchemaGuardConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(ProductionSchemaVersionGuard.class);
                    FlywayMigrationStrategy strategy = context.getBean(FlywayMigrationStrategy.class);
                    // 誤って spring.flyway.enabled=true で起動しても、Spring BootはこのstrategyへFlywayを渡す。
                    assertThatThrownBy(() -> strategy.migrate(null))
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("起動時のFlyway migrateを禁止");
                });
    }

    @Test
    void prod以外のprofileではguardもmigrate拒否も登録しない() {
        new ApplicationContextRunner()
                .withInitializer(context -> context.getEnvironment().setActiveProfiles("test"))
                .withBean(DataSource.class, ProductionSchemaVersionGuardTest::h2)
                .withUserConfiguration(ProductionSchemaGuardConfiguration.class)
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).doesNotHaveBean(ProductionSchemaVersionGuard.class);
                    assertThat(context).doesNotHaveBean(FlywayMigrationStrategy.class);
                });
    }

    // ---------------------------------------------------------------- helper

    private static ProductionSchemaVersionGuard.Entry entry(String version, MigrationState state) {
        return new ProductionSchemaVersionGuard.Entry(version, state,
                version == null ? "R__example.sql" : "V" + version.replace('.', '_') + "__example.sql");
    }

    private static ProductionSchemaVersionGuard.Entry repeatable(String script, MigrationState state) {
        return new ProductionSchemaVersionGuard.Entry(null, state, script);
    }

    private static DataSource h2() {
        return new DriverManagerDataSource(
                "jdbc:h2:mem:schema_guard_" + UUID.randomUUID().toString().replace("-", "")
                        + ";DB_CLOSE_DELAY=-1;MODE=MySQL", "sa", "");
    }

    private static void migrate(DataSource dataSource, String... locations) {
        Flyway.configure()
                .dataSource(dataSource)
                .locations(locations)
                .placeholders(Map.of("guard_secret", "guard-placeholder-value"))
                .load()
                .migrate();
    }
}
