package com.ses.migrator;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.CoreErrorCode;
import org.flywaydb.core.api.ErrorCode;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.MigrationVersion;
import org.flywaydb.core.api.output.ValidateOutput;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * {@code upgrade} の前の、DB の適用の記録と製品の JAR の変更の照合。適用の記録が成功だけで、{@code --from-version} が実際の最新と一致し、
 * これから適用する変更が続きだけ（抜け・余分・内容の違いが無い）の時だけ通す。
 *
 * @param current  適用済みの最新の版（無ければ {@code null}）
 * @param latest   製品の JAR の最新の版（無ければ {@code null}）
 * @param pending     これから適用する版（昇順）
 * @param repeatables 終わったと言えない繰返しの変更（未適用、または内容が変わったもの。一度は成功した初期管理者の変更を除く）
 * @param problems    通さない理由（空なら通す）
 */
record MigrationPlan(String current, String latest, List<String> pending, List<String> repeatables, List<String> problems) {

    private static final int MAX_LISTED = 10;

    /** 照合に使う項目だけの写し（{@code version} は Repeatable では {@code null}）。 */
    record Entry(String version, MigrationState state, String script) {
    }

    /**
     * この製品の変更が全て適用済みか。初期管理者の password の変更だけは、照合に本物の hash を使わないので常に「内容が変わった」に見えるため、
     * <b>成功の記録がある時だけ</b>終わったと見る（一度も成功していなければ、初回の作成がその前か途中で切れている。更新の途中で切れた跡は、
     * 作業用の procedure の残りとして事後の確認で分かる）。
     */
    boolean complete() {
        return problems.isEmpty() && pending.isEmpty() && repeatables.isEmpty();
    }

    /** 製品の JAR の最新の版（無ければ {@code null}）。 */
    static String latest(Flyway inspection) {
        return Arrays.stream(inspection.info().all()).filter(info -> info.getVersion() != null && info.getState().isResolved())
                .map(MigrationInfo::getVersion).max(java.util.Comparator.naturalOrder()).map(MigrationVersion::getVersion).orElse(null);
    }

    static MigrationPlan read(Flyway inspection, String fromVersion) {
        List<Entry> entries = Arrays.stream(inspection.info().all()).map(MigrationPlan::entry).toList();
        MigrationPlan plan = evaluate(entries, fromVersion);
        List<String> problems = new ArrayList<>(plan.problems());
        for (ValidateOutput invalid : inspection.validateWithResult().invalidMigrations) {
            ErrorCode code = invalid.errorDetails == null ? null : invalid.errorDetails.errorCode;
            // Repeatable の未適用・内容の変更は、適用の対象（初期管理者の hash を変えた時を含む）なので照合の失敗にしない
            // （Flyway 11 から ErrorCode は interface になり、値は CoreErrorCode の enum にある）
            if (code == CoreErrorCode.OUTDATED_REPEATABLE_MIGRATION
                    || code == CoreErrorCode.RESOLVED_REPEATABLE_MIGRATION_NOT_APPLIED) {
                continue;
            }
            String version = invalid.version == null || invalid.version.isEmpty() ? "" : "（版 " + invalid.version + "）";
            problems.add("適用済みの変更の内容が、この製品の JAR と違います" + version);
        }
        return new MigrationPlan(plan.current(), plan.latest(), plan.pending(), plan.repeatables(), limit(problems));
    }

    private static Entry entry(MigrationInfo info) {
        return new Entry(info.getVersion() == null ? null : info.getVersion().getVersion(), info.getState(), info.getScript());
    }

    static MigrationPlan evaluate(List<Entry> entries, String fromVersion) {
        List<String> problems = new ArrayList<>();
        List<MigrationVersion> pending = new ArrayList<>();
        List<String> repeatables = new ArrayList<>();
        Set<String> applied = new HashSet<>();
        MigrationVersion current = null;
        MigrationVersion latest = null;
        for (Entry entry : entries) {
            MigrationState state = entry.state();
            if (state.isFailed()) {
                problems.add("失敗した変更の記録が残っています" + label(entry));
                continue;
            }
            if (entry.version() == null) {
                switch (state) {
                    case PENDING -> repeatables.add(entry.script());
                    // 適用済み（内容が変わっていれば、上の「これから適用する」行が別にある）
                    case SUCCESS, OUTDATED, SUPERSEDED -> applied.add(entry.script());
                    case MISSING_SUCCESS, FUTURE_SUCCESS ->
                            problems.add("この製品の JAR に無い変更が適用されています" + label(entry));
                    default -> problems.add("適用の記録の状態が想定と違います" + label(entry));
                }
                continue;
            }
            MigrationVersion version = MigrationVersion.fromVersion(entry.version());
            if (state.isResolved() && (latest == null || version.compareTo(latest) > 0)) {
                latest = version;
            }
            switch (state) {
                case SUCCESS -> current = current == null || version.compareTo(current) > 0 ? version : current;
                case PENDING -> pending.add(version);
                case IGNORED -> problems.add("適用済みの最新より前に、適用されていない変更（抜け）があります" + label(entry));
                case MISSING_SUCCESS, FUTURE_SUCCESS ->
                        problems.add("この製品の JAR に無い変更が適用されています（DB がより新しい版で更新されている等）" + label(entry));
                default -> problems.add("適用の記録の状態が想定と違います" + label(entry));
            }
        }
        if (current == null) {
            problems.add("適用の記録がありません（更新ではなく初回の作成の対象です）");
        } else {
            MigrationVersion newest = current;
            if (pending.stream().anyMatch(version -> version.compareTo(newest) <= 0)) {
                problems.add("適用済みの最新より前の変更が未適用です");
            }
            int difference = fromVersion == null ? 0 : current.compareTo(MigrationVersion.fromVersion(fromVersion));
            if (difference > 0) {
                problems.add("DB の最新の版（" + current.getVersion() + "）が --from-version より新しいです。前の更新が途中で切れたか、別の作業が更新した"
                        + "可能性があります。--from-version を書き換えて続けず、前の更新の証拠と配備の記録を確かめてください");
            } else if (difference < 0) {
                problems.add("DB の最新の版（" + current.getVersion() + "）が --from-version より古いです。接続先と、今の版を確かめてください");
            }
        }
        if (latest == null) {
            problems.add("製品の JAR に変更がありません（JAR が壊れています）");
        }
        pending.sort(null);
        repeatables.removeIf(script -> AdminInitialPassword.SCRIPT.equals(script) && applied.contains(script));
        return new MigrationPlan(current == null ? null : current.getVersion(), latest == null ? null : latest.getVersion(),
                pending.stream().map(MigrationVersion::getVersion).toList(), List.copyOf(repeatables), limit(problems));
    }

    private static List<String> limit(List<String> problems) {
        if (problems.size() <= MAX_LISTED) {
            return List.copyOf(problems);
        }
        List<String> listed = new ArrayList<>(problems.subList(0, MAX_LISTED));
        listed.add("ほか " + (problems.size() - MAX_LISTED) + " 件");
        return List.copyOf(listed);
    }

    private static String label(Entry entry) {
        return "（" + (entry.version() == null ? entry.script() : "版 " + entry.version()) + "）";
    }
}
