package com.ses.config;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 本番の起動時schema guard（配備決定P-3: migrationは専用Flyway jobだけが実行し、アプリinstanceは実行しない）。
 *
 * <p>本番は {@code spring.flyway.enabled=false} で起動時migrateを行わない。その代わりに、artifactが持つ
 * migration（{@code spring.flyway.locations}）とDBの {@code flyway_schema_history} を照合し、次のいずれかなら
 * 起動を中止する（理由はERROR logと起動失敗の例外messageに出す）。
 * <ul>
 *   <li>適用履歴が1件も無い（Flyway job未実行、または接続先DBの誤り）</li>
 *   <li>失敗したmigration（versioned / repeatable）が履歴に残っている</li>
 *   <li>artifactにあるversioned migrationが未適用（pending / ignored）</li>
 *   <li>artifactにあるrepeatable migrationが一度も適用されていない（同じscriptの成功適用が履歴に無い）</li>
 *   <li>artifactに無いversioned migrationが適用済み（DBがartifactより新しい、または別artifact）</li>
 *   <li>成功済みの最新versionがartifactの最新versioned migrationと一致しない</li>
 *   <li>移行用のimageのDBの変更が途中で終わった印（{@link DatabaseChangeMark}）がある。変更の途中で強制終了すると、履歴の行が変わらず、
 *       上の照合だけでは旧版のappが半分だけ変わったschemaの上で起動してしまう（全ての適用が終わった印では止めない）</li>
 * </ul>
 *
 * <p>期待versionはコードへ固定せず、Flyway自身にartifactのmigrationを解決させて求める。
 * db/migration-prod にversioned migrationを置いた場合も同じ規則で照合される（test側の
 * {@code LatestMigrationVersion.LATEST} との一致は {@code MigrationScriptIntegrityTest} が固定する）。
 *
 * <p>placeholderの置換は行わない。初期管理者パスワードhashをアプリinstanceへ渡さないためで、
 * そのためplaceholderを含むRepeatableのchecksumはjobと一致しない。Repeatableは「失敗が無いこと」と
 * 「同じscriptが一度は成功適用されていること」を確認し、checksumの一致は見ない。
 *
 * <p>{@link SmartInitializingSingleton} で全singleton生成後・Tomcatのconnector開始とscheduler登録の前に
 * 実行する（失敗するとportを開かず、{@code @Scheduled} も1回も走らない）。読むだけでDBへは書かない。
 */
public class ProductionSchemaVersionGuard implements SmartInitializingSingleton {

    private static final Logger log = LoggerFactory.getLogger(ProductionSchemaVersionGuard.class);

    /** Flywayの履歴表（既定の名前。readMigrationsも既定のまま読む）。 */
    private static final String HISTORY_TABLE = "flyway_schema_history";

    /** 起動失敗messageに列挙する問題の上限（全件未適用のときにmessageが巨大にならないようにする）。 */
    static final int MAX_LISTED_PROBLEMS = 10;

    private final DataSource dataSource;
    private final List<String> locations;
    private final boolean outOfOrder;

    public ProductionSchemaVersionGuard(DataSource dataSource, List<String> locations, boolean outOfOrder) {
        this.dataSource = dataSource;
        this.locations = List.copyOf(locations);
        this.outOfOrder = outOfOrder;
    }

    @Override
    public void afterSingletonsInstantiated() {
        verify();
    }

    /** 照合して不一致なら {@link IllegalStateException} で起動を止める。一致すれば最新versionを返す。 */
    public String verify() {
        if (changing()) {
            // 行の照合より先に見る（行の照合の文は「migrateを実行し」なので、途中のDBでは誤った案内になる）
            String message = "[schema guard] DBの更新が途中で終わっているため起動を中止します。移行用のimageの手順書の「失敗した時の判断」に"
                    + "従ってください（まず verify で状態を確かめます。appを起動せず、migrateも再実行しないでください）";
            log.error(message);
            throw new IllegalStateException(message);
        }
        List<Entry> entries;
        try {
            entries = readMigrations();
        } catch (RuntimeException e) {
            // 例外の message は接続先（JDBC URL）と利用者名を含み得るため、文言には型だけを出す（stack は log の設定に従う）
            String message = "[schema guard] flyway_schema_historyを確認できないため起動を中止します"
                    + "（DB接続・権限・locationsを確認してください）: " + e.getClass().getSimpleName();
            log.error(message, e);
            throw new IllegalStateException(message, e);
        }
        Result result = evaluate(entries);
        if (!result.ok()) {
            String message = result.message();
            log.error(message);
            throw new IllegalStateException(message);
        }
        log.info("[schema guard] DBのschemaはartifactの最新migration V{} と一致しています", result.expectedVersion());
        return result.expectedVersion();
    }

    /**
     * 照合の結果だけを返す（log に出さず、起動を止める文も作らない）。移行用の image の事後の確認が、app の起動の時と同じ照合に使う。
     * 読めない時は例外のまま（呼出し側が扱う）。
     */
    public List<String> problems() {
        return evaluate(readMigrations()).problems();
    }

    /** DBの変更が途中の印があるか。読めない時（履歴表が無い・権限・MySQLでない試験のDB）は、今までどおり行の照合だけで決める。 */
    private boolean changing() {
        try (Connection connection = dataSource.getConnection()) {
            return DatabaseChangeMark.applying(DatabaseChangeMark.read(connection, HISTORY_TABLE));
        } catch (SQLException | RuntimeException unreadable) {
            return false;
        }
    }

    private List<Entry> readMigrations() {
        Flyway flyway = Flyway.configure(getClass().getClassLoader())
                .dataSource(dataSource)
                .locations(locations.toArray(String[]::new))
                .outOfOrder(outOfOrder)
                .placeholderReplacement(false)
                .load();
        return Arrays.stream(flyway.info().all())
                .map(ProductionSchemaVersionGuard::toEntry)
                .toList();
    }

    private static Entry toEntry(MigrationInfo info) {
        return new Entry(info.getVersion() == null ? null : info.getVersion().getVersion(),
                info.getState(), info.getScript());
    }

    /**
     * Flywayの {@link MigrationInfo} を判定に必要な項目だけへ写したもの。
     *
     * @param version versioned migrationのversion（repeatableは {@code null}）
     */
    record Entry(String version, MigrationState state, String script) {

        String label() {
            return (version == null ? "R" : "V" + version) + "（" + script + ", " + state.getDisplayName() + "）";
        }
    }

    /**
     * 判定結果。{@code problems} が空なら起動してよい。文言は企業の IT が読むため、移行用の image の命令を指し、repository の中の
     * 手順（deploy-runbook・Maven の job）は書かない。
     */
    record Result(List<String> problems, String expectedVersion, String appliedVersion) {

        boolean ok() {
            return problems.isEmpty();
        }

        String message() {
            StringBuilder text = new StringBuilder("[schema guard] DBのschemaがartifactと一致しないため起動を中止します。")
                    .append("移行用のimageの migrate を実行し、その結果を確認してください。")
                    .append(" artifactの最新versioned migration=").append(expectedVersion == null ? "なし" : "V" + expectedVersion)
                    .append(", DBの成功済み最新version=").append(appliedVersion == null ? "なし" : "V" + appliedVersion)
                    .append(", 問題").append(problems.size()).append("件: ");
            int listed = Math.min(problems.size(), MAX_LISTED_PROBLEMS);
            text.append(String.join(" / ", problems.subList(0, listed)));
            if (problems.size() > listed) {
                text.append(" / ほか").append(problems.size() - listed).append("件");
            }
            return text.toString();
        }
    }

    /** artifact側（解決済み）とDB側（適用済み）の状態から、起動してよいかを判定する。 */
    static Result evaluate(List<Entry> entries) {
        List<String> problems = new ArrayList<>();
        MigrationVersion expected = null;
        MigrationVersion applied = null;
        boolean anyApplied = false;
        // 一度でも成功適用されたRepeatableのscript名（OUTDATED / SUPERSEDED / SUCCESS 等）。
        Set<String> appliedRepeatables = new HashSet<>();
        for (Entry entry : entries) {
            if (entry.version() == null && entry.script() != null && entry.state() != MigrationState.DELETED
                    && entry.state().isApplied() && !entry.state().isFailed()) {
                appliedRepeatables.add(entry.script());
            }
        }
        for (Entry entry : entries) {
            MigrationState state = entry.state();
            if (state.isApplied()) {
                anyApplied = true;
            }
            if (state.isFailed()) {
                problems.add("失敗したmigrationが履歴に残っています: " + entry.label());
                continue;
            }
            if (state == MigrationState.DELETED) {
                continue;
            }
            if (entry.version() == null) {
                // placeholderを置換しないため、placeholderを含むRepeatable（初期管理者hash）はjobとchecksumが一致せず
                // 「適用済み行 OUTDATED + 解決済み行 PENDING」になる。同じscriptの成功適用が履歴にある場合だけ
                // 未適用を許し、一度も適用されていないRepeatable（jobのlocations漏れ・job未実行）は起動を止める（review P2-2）。
                if (!state.isApplied() && !appliedRepeatables.contains(entry.script())) {
                    problems.add("artifactのRepeatable migrationが一度も適用されていません"
                            + "（移行用のimageの migrate が未実行、またはappと違う版のimageで実行した）: " + entry.label());
                }
                continue;
            }
            switch (state) {
                case PENDING, IGNORED, ABOVE_TARGET ->
                        problems.add("artifactのmigrationが未適用です: " + entry.label());
                case MISSING_SUCCESS, FUTURE_SUCCESS ->
                        problems.add("artifactに無いmigrationが適用済みです（DBが別のartifactで更新されています）: "
                                + entry.label());
                default -> {
                    // SUCCESS / BASELINE / BELOW_BASELINE / OUT_OF_ORDER 等は整合している
                }
            }
            MigrationVersion version = MigrationVersion.fromVersion(entry.version());
            if (state.isResolved() && (expected == null || version.compareTo(expected) > 0)) {
                expected = version;
            }
            if (state.isApplied() && (applied == null || version.compareTo(applied) > 0)) {
                applied = version;
            }
        }
        if (!anyApplied) {
            problems.add(0, "flyway_schema_historyに適用履歴がありません（移行用のimageの migrate が未実行、または接続先DBの誤り）");
        }
        if (expected == null) {
            problems.add("artifactにversioned migrationがありません（locationsの設定を確認してください）");
        } else if (applied == null || applied.compareTo(expected) != 0) {
            problems.add("成功済みの最新version（" + (applied == null ? "なし" : "V" + applied.getVersion())
                    + "）がartifactの最新versioned migration（V" + expected.getVersion() + "）と一致しません");
        }
        return new Result(List.copyOf(problems),
                expected == null ? null : expected.getVersion(),
                applied == null ? null : applied.getVersion());
    }
}
