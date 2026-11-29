package com.ses.migrator;

import com.ses.config.ProductionAdminInitialPasswordFlywayCallback;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.flywaydb.core.internal.configuration.ConfigUtils;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Flyway の設定。原本は {@code ops/flyway/*.conf}（build が JAR の中の {@value #DIRECTORY} へそのまま複写する。Maven の専用 job と
 * 同じ file）で、接続・初期管理者の hash と、下の {@link #configure} が固定する値だけを足す。
 */
final class FlywayJob {

    static final String DIRECTORY = "migrator/flyway/";
    /** 業務の DB。 */
    static final String APPLICATION = DIRECTORY + "flyway-prod.conf";
    /** 保全の記録の DB（Journal）。 */
    static final String JOURNAL = DIRECTORY + "flyway-privacy-journal.conf";

    /**
     * 記録と artifact の照合だけに使う、形の正しい hash（どの password にも一致しない）。適用には使わない
     * （{@link #inspection} だけが使い、{@code migrate} を呼ばない）。
     */
    private static final String INSPECTION_HASH = "$2a$10$" + ".".repeat(53);

    /** Flyway の接続の session の {@code wait_timeout}（秒。DDL の lock を持つ既存の callback と同じ 24 時間）。 */
    static final int SESSION_WAIT_TIMEOUT_SECONDS = 86_400;

    private FlywayJob() {
    }

    /** 設定 file の key と値（Flyway の Maven plugin と同じ parser）。 */
    static Map<String, String> load(String resource) {
        InputStream in = FlywayJob.class.getClassLoader().getResourceAsStream(resource);
        if (in == null) {
            throw new IllegalStateException("設定 file が製品の JAR にありません: " + resource);
        }
        try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return ConfigUtils.loadConfigurationFromReader(reader);
        } catch (IOException unreadable) {
            throw new IllegalStateException("設定 file を読めません: " + resource);
        }
    }

    static List<String> locations(String resource) {
        return Arrays.stream(load(resource).getOrDefault("flyway.locations", "").split(",")).map(String::strip)
                .filter(location -> !location.isEmpty()).toList();
    }

    /** 履歴表の名前（設定に無ければ Flyway の既定）。 */
    static String historyTable(String resource) {
        return load(resource).getOrDefault("flyway.table", "flyway_schema_history");
    }

    /** 適用に使う設定。設定 file の callback（class 名）に、migrator 自身の callback を足す。 */
    static Flyway migration(DatabaseKind kind, JdbcTarget target, String user, String password, String adminHash, MigrationGate gate) {
        return configure(load(kind.resource()), kind.resource(), target, user, password, adminHash)
                .callbacks(gate, gate.applied())
                // Flyway の接続（変更の実行と適用の記録は同じ接続）は、DDL の lock・作業の印を待つ間は使われない。その間に server が切ると、
                // 変更を始める直前に失敗するため、この接続だけ長くする
                .initSql("SET SESSION wait_timeout = " + SESSION_WAIT_TIMEOUT_SECONDS)
                .load();
    }

    /**
     * 記録と artifact の照合だけに使う設定。callback を持たない（既存の callback には DDL を行うものがあり、読取りだけの検査で
     * 動かさない）。
     */
    static Flyway inspection(DatabaseKind kind, JdbcTarget target, String user, String password) {
        Map<String, String> settings = new LinkedHashMap<>(load(kind.resource()));
        // class 名で書かれた callback は callbacks(...) では消えないため、設定から外す
        settings.remove("flyway.callbacks");
        return configure(settings, kind.resource(), target, user, password, INSPECTION_HASH)
                // 未適用は検査の対象（続きかどうか）なので、照合の失敗にしない。既定の「未来の変更は無視」は外す
                .ignoreMigrationPatterns("*:pending")
                .load();
    }

    private static FluentConfiguration configure(Map<String, String> settings, String resource, JdbcTarget target,
                                                 String user, String password, String adminHash) {
        FluentConfiguration configuration = Flyway.configure(FlywayJob.class.getClassLoader())
                .configuration(settings)
                .dataSource(target.url(), user, password)
                // log は logback（MigratorLogging が INFO に固定したもの）だけへ出す
                .loggers("slf4j")
                // 設定 file の値（true。手で作った古い DB を引き継ぐためのもの）によらず、既存の schema を「適用済み」と見なさない。
                // 見なすと、履歴表の無い空でない schema（接続先の誤りなど）を V9 まで適用済みとして扱い、V10 から変更を始めてしまう。
                // migrator は空の schema（fresh）か、履歴表のある schema（upgrade）だけを扱う
                .baselineOnMigrate(false);
        if (adminHash != null && APPLICATION.equals(resource)) {
            configuration.placeholders(Map.of(ProductionAdminInitialPasswordFlywayCallback.PLACEHOLDER, adminHash));
        }
        return configuration;
    }
}
