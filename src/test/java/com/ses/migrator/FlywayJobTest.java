package com.ses.migrator;

import com.ses.config.DatabaseChangeMark;
import com.ses.config.LegacyDatabaseFlywayCallback;
import com.ses.config.ProductionAdminInitialPasswordFlywayCallback;
import com.ses.config.ProductionBackupDdlFreezeFlywayCallback;
import com.ses.migration.PrivacyJournalFlywayJobConfig;
import com.ses.migration.ProductionFlywayJobConfig;
import org.flywaydb.core.api.configuration.Configuration;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** migrator が使う Flyway の設定（DB 不要）。原本は {@code ops/flyway} の file だけで、Maven の専用 job と同じ設定を使う。 */
class FlywayJobTest {

    private static final JdbcTarget TARGET = new JdbcTarget("jdbc:mysql://db.example/ses_manager_db?sslMode=VERIFY_IDENTITY",
            "db.example", "ses_manager_db", null);
    private static final String HASH = "$2a$10$" + "a".repeat(53);
    private static final MigrationGate GATE = new MigrationGate(new MigratorShutdown(), connection -> 1L, connection -> {
    }, connection -> {
    }, connection -> {
    });

    @Test
    void JARの中の設定は原本と同じ内容である() throws IOException {
        for (String name : List.of("flyway-prod.conf", "flyway-privacy-journal.conf")) {
            try (InputStream in = FlywayJob.class.getClassLoader().getResourceAsStream(FlywayJob.DIRECTORY + name)) {
                assertThat(in).as(name + " が resource に在る（build の複写）").isNotNull();
                assertThat(in.readAllBytes()).as(name).isEqualTo(Files.readAllBytes(Path.of("ops/flyway", name)));
            }
        }
        assertThat(Path.of("src/main/resources", FlywayJob.DIRECTORY)).as("複写を repository に置かない（原本は1つ）").doesNotExist();
        assertThat(FlywayJob.load(FlywayJob.APPLICATION)).isEqualTo(ProductionFlywayJobConfig.load());
        assertThat(FlywayJob.load(FlywayJob.JOURNAL)).isEqualTo(PrivacyJournalFlywayJobConfig.load());
    }

    @Test
    void 適用の設定は専用jobと同じlocationとcallbackで空でないschemaを適用済みと見なさない() {
        Configuration configuration = FlywayJob.migration(DatabaseKind.APPLICATION, TARGET, "user", "password", HASH, GATE).getConfiguration();

        assertThat(Arrays.stream(configuration.getLocations()).map(Object::toString).toList())
                .containsExactlyInAnyOrder("classpath:db/migration", "classpath:db/migration-prod");
        assertThat(Arrays.stream(configuration.getCallbacks()).map(callback -> callback.getClass().getName()).toList())
                .containsExactlyInAnyOrder(ProductionAdminInitialPasswordFlywayCallback.class.getName(),
                        ProductionBackupDdlFreezeFlywayCallback.class.getName(), LegacyDatabaseFlywayCallback.class.getName(),
                        GATE.getClass().getName(), GATE.applied().getClass().getName());
        assertThat(Arrays.stream(configuration.getCallbacks()).map(callback -> callback.getCallbackName()).sorted().toList())
                .as("同じ event は名前の順に動く").containsExactly("AdminInitialPasswordHashCheck", "AppliedMark", "BackupDdlFreezeLock",
                        "DatabaseRecheck", "LegacyDatabaseFlywayCallback");
        assertThat(Arrays.stream(configuration.getCallbacks()).filter(DatabaseChangeMark.Writer.class::isInstance).toList())
                .as("「途中なら始めない」の検査は、migrator 自身の実行では migrator の callback が行う").containsExactly(GATE);
        assertThat(configuration.getInitSql()).as("記録を書く接続を server に切らせない").isEqualTo("SET SESSION wait_timeout = 86400");
        assertThat(FlywayJob.load(FlywayJob.APPLICATION)).as("設定 file の値は変えない").containsEntry("flyway.baselineOnMigrate", "true");
        assertThat(configuration.isBaselineOnMigrate()).isFalse();
        assertThat(configuration.isCleanDisabled()).isTrue();
        assertThat(configuration.isOutOfOrder()).isFalse();
        assertThat(configuration.isValidateOnMigrate()).isTrue();
        assertThat(configuration.isFailOnMissingLocations()).isTrue();
        assertThat(configuration.getPlaceholders())
                .containsExactlyEntriesOf(java.util.Map.of(ProductionAdminInitialPasswordFlywayCallback.PLACEHOLDER, HASH));
        assertThat(configuration.getLoggers()).containsExactly("slf4j");
    }

    /**
     * 「途中なら始めない」の検査を飛ばせるのは、lock の後に検査の時の印のままかを自分で確かめる {@link MigrationGate} だけ。設定 file の class 名から
     * 作れる class（引数の無い constructor を持つ）が {@link DatabaseChangeMark.Writer} を実装すると、専用の Flyway job の検査が効かなくなる。
     */
    @Test
    void 印を書く側のcallbackはMigrationGateだけで設定fileから作れない() throws Exception {
        List<String> writers = new ArrayList<>();
        Path classes = Path.of(MigrationGate.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        try (Stream<Path> files = Files.walk(classes.resolve("com/ses"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).toList()) {
                String name = classes.relativize(file).toString().replace('\\', '/').replace('/', '.').replaceAll("\\.class$", "");
                Class<?> type;
                try {
                    type = Class.forName(name, false, getClass().getClassLoader());
                } catch (ClassNotFoundException | LinkageError unavailable) {
                    continue;
                }
                if (DatabaseChangeMark.Writer.class.isAssignableFrom(type) && !type.isInterface()) {
                    writers.add(name);
                }
            }
        }
        assertThat(writers).containsExactly(MigrationGate.class.getName());
        assertThat(MigrationGate.class.getDeclaredConstructors()).allSatisfy(constructor -> assertThat(constructor.getParameterCount()).isPositive());
        assertThat(java.lang.reflect.Modifier.isPublic(MigrationGate.class.getModifiers())).isFalse();
    }

    @Test
    void 照合の設定はcallbackを持たず渡されたhashを使わない() {
        Configuration configuration = FlywayJob.inspection(DatabaseKind.APPLICATION, TARGET, "user", "password").getConfiguration();

        assertThat(configuration.getCallbacks()).as("読取りだけの検査で補償の DDL や lock を動かさない").isEmpty();
        assertThat(configuration.isBaselineOnMigrate()).isFalse();
        assertThat(configuration.getIgnoreMigrationPatterns()).hasSize(1);
        assertThat(configuration.getPlaceholders().values()).allSatisfy(value -> assertThat(value).matches("\\$2a\\$10\\$[./A-Za-z0-9]{53}"));
    }

    @Test
    void Journalの設定は独立の履歴表とlocationで業務の設定を持たない() {
        Configuration configuration = FlywayJob.migration(DatabaseKind.JOURNAL, TARGET, "user", "password", null, GATE).getConfiguration();

        assertThat(configuration.getTable()).isEqualTo(PrivacyJournalFlywayJobConfig.HISTORY_TABLE);
        assertThat(FlywayJob.historyTable(FlywayJob.JOURNAL)).isEqualTo(PrivacyJournalFlywayJobConfig.HISTORY_TABLE);
        assertThat(FlywayJob.historyTable(FlywayJob.APPLICATION)).isEqualTo("flyway_schema_history");
        assertThat(Arrays.stream(configuration.getLocations()).map(Object::toString).toList())
                .containsExactly(PrivacyJournalFlywayJobConfig.LOCATION);
        assertThat(Arrays.stream(configuration.getCallbacks()).map(callback -> callback.getCallbackName()))
                .as("業務の callback を持たず、設定 file の「途中なら始めない」callback と、migrator 自身の callback だけ")
                .containsExactlyInAnyOrder("DatabaseRecheck", "AppliedMark", "UnfinishedDatabaseChange");
        assertThat(FlywayJob.inspection(DatabaseKind.JOURNAL, TARGET, "user", "password").getConfiguration().getCallbacks()).isEmpty();
        assertThat(configuration.getInitSql()).isEqualTo("SET SESSION wait_timeout = 86400");
        assertThat(configuration.getPlaceholders()).isEmpty();
        assertThat(configuration.isBaselineOnMigrate()).isFalse();
    }

    @Test
    void 環境変数から設定を読ませずlogの出力も自分で書かない() throws IOException {
        try (var files = Files.walk(Path.of("src/main/java/com/ses/migrator"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                String source = Files.readString(file).replaceAll("(?s)/\\*.*?\\*/", "").replaceAll("//[^\\n]*", "");
                assertThat(source).as(file.toString()).doesNotContain(".envVars(", "printStackTrace", "SPRING_PROFILES_ACTIVE",
                        "SpringApplication", "System.getProperty(\"ses");
            }
        }
    }
}
