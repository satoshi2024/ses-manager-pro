package com.ses.migrator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * DB を過去の時点に戻した後、app を起動する前の命令（AWS の戻す手順書）。戻した DB では、表ごとの ID の続き（AUTO_INCREMENT）と月ごとの番号が
 * 戻した時点に戻り、その後に作られて失われた登録の ID と番号が、別の登録にもう一度振られる。{@code restore advance-ids} は ID の続きを先へ進め、
 * {@code restore lost-records} は、名前を変えて残した古い instance にだけある登録を一覧にする（読むだけ）。
 */
final class RestoreCommands {

    static final String COMPARE_HOST = "compare-host";
    static final String MARGIN = "margin";
    /**
     * 余裕の既定（1 億）。古い instance と比べない時は、この値だけで、戻す時点から止めた時刻までに1つの表に作られた行の数を越えなければならない。
     * DB を戻せる範囲は最大で 35 日で、最も多く行を足す表（操作の記録など）に 1 日 100 万行を見込んでも 3,500 万行で、その 3 倍ほどの余裕がある。
     * ID の列は全て符号付きの bigint（上限 約 922 京）なので、戻す作業を何度繰り返しても上限に近づかず、2^31 未満にも長く収まる。
     */
    static final long DEFAULT_MARGIN = 100_000_000L;
    static final long MIN_MARGIN = 1_000L;
    static final long MAX_MARGIN = 1_000_000_000L;
    static final String GROUP = "ID の続き";
    static final String LOST = "戻す時点より後の登録";
    static final String COMPARED = "比べる instance";

    private static final Logger log = LoggerFactory.getLogger(RestoreCommands.class);
    private static final DatabaseKind KIND = DatabaseKind.APPLICATION;
    private static final Pattern DIGITS = Pattern.compile("[1-9][0-9]{0,9}");
    /** 移行用の task definition で実行する（初期管理者と app の password は、在っても使わない）。 */
    private static final Set<String> ENVIRONMENT = Set.of(MigratorEnvironment.URL, MigratorEnvironment.USER, MigratorEnvironment.PASSWORD,
            MigratorEnvironment.ADMIN_HASH, MigratorEnvironment.ADMIN_PASSWORD, MigratorEnvironment.APP_PASSWORD);
    private static final String RERUN = "ID の続きを進める途中で止まりました。進め終えた表は、そのままで害はありません。app を起動せず、理由を直してから、"
            + "同じ命令を同じ引数で実行し直してください（進め終えた表は変えず、残りの表だけを進めます）。snapshot から戻さないでください";

    private RestoreCommands() {
    }

    static List<MigratorCommand> all() {
        return List.of(new AdvanceIds(), new LostRecordsCommand());
    }

    /** {@code --margin}（省けば {@link #DEFAULT_MARGIN}）。 */
    static long margin(MigratorArguments arguments) throws MigratorException {
        String value = arguments.optional(MARGIN);
        if (value == null) {
            return DEFAULT_MARGIN;
        }
        if (!DIGITS.matcher(value).matches() || Long.parseLong(value) < MIN_MARGIN || Long.parseLong(value) > MAX_MARGIN) {
            throw new MigratorException(MigratorExit.USAGE, "--" + MARGIN + " は " + MIN_MARGIN + " から " + MAX_MARGIN
                    + " までの整数で書きます（区切りの記号を付けない）");
        }
        return Long.parseLong(value);
    }

    /** 最後に適用した DB の版。 */
    static String latestVersion(Connection connection) throws SQLException {
        return MigratorConnections.scalar(connection, "SELECT version FROM " + KIND.historyTable()
                + " WHERE version IS NOT NULL AND success = 1 ORDER BY installed_rank DESC LIMIT 1");
    }

    /** 比べる instance へ、同じ利用者で、読取り専用で接続する。 */
    private static Connection openCompare(JdbcTarget compare, String user, String password, boolean optional) throws MigratorException {
        try {
            return MigratorConnections.openReadOnly(compare, user, password);
        } catch (MigratorException refused) {
            throw new MigratorException(MigratorExit.CONNECTION_FAILED, "比べる instance（--" + COMPARE_HOST + "）へ接続できません（"
                    + refused.getMessage() + "）。何も変えていません" + (optional
                    ? "。古い instance が止まっている・壊れている時は、--" + COMPARE_HOST + " を外して実行します（余裕の値だけで進めます）" : ""));
        }
    }

    /**
     * 比べる instance が、戻した DB と別の server で、同じ名前の schema・同じ DB の版であることを確かめ、証拠に書く。
     *
     * @param restored 戻した DB の server の値（{@link ServerConditions#read}）
     */
    static void compared(Connection old, Map<String, String> restored, String restoredVersion, String schema, MigratorEvidence evidence)
            throws SQLException {
        Map<String, String> values = ServerConditions.read(old);
        String version = latestVersion(old);
        Map<String, Object> server = new LinkedHashMap<>();
        server.put("serverUuid", values.get("server_uuid"));
        server.put("hostname", values.get("hostname"));
        server.put("latestVersion", version);
        server.put("lastOperationAt", LostRecords.lastOperationAt(old));
        evidence.schema("compare", server);
        evidence.check(COMPARED, "比べる instance の schema が、戻した DB と同じ名前", schema.equals(values.get("database")), values.get("database"),
                "--" + COMPARE_HOST + " に、名前を変えて残した古い instance の host 名を書きます");
        boolean sameUuid = values.get("server_uuid").equals(restored.get("server_uuid"));
        boolean sameHost = values.get("hostname").equals(restored.get("hostname"));
        evidence.check(COMPARED, "比べる instance が、戻した DB と別の server", !(sameUuid && sameHost),
                "server_uuid が" + (sameUuid ? "同じ" : "違う") + "・hostname が" + (sameHost ? "同じ" : "違う"),
                "2 つの接続先が同じ server です。名前の入替えが DNS にまだ反映されていない（--expect-host が古い instance に繋がる）か、--"
                        + COMPARE_HOST + " が戻した DB を指しています。10 分ほど置いて、host 名を確かめてから実行し直してください");
        evidence.check(COMPARED, "比べる instance の DB の版が、戻した DB と同じ", version != null && version.equals(restoredVersion),
                "戻した DB " + restoredVersion + "、比べる instance " + version,
                "--" + COMPARE_HOST + " が、名前を変えて残した古い instance かを確かめてください");
    }

    /** {@code restore advance-ids}。 */
    static final class AdvanceIds implements MigratorCommand {

        @Override
        public String name() {
            return "restore advance-ids";
        }

        @Override
        public Set<String> options() {
            return Set.of(JdbcTarget.EXPECT_HOST, JdbcTarget.EXPECT_SCHEMA, COMPARE_HOST, MARGIN);
        }

        @Override
        public Set<String> environment() {
            return ENVIRONMENT;
        }

        @Override
        public String usage() {
            return "restore advance-ids --expect-host=<戻した DB の host> --expect-schema=<schema> [--compare-host=<古い instance の host>]"
                    + " [--margin=<余裕>]\n"
                    + "      DB を過去の時点に戻した後、app を起動する前に、全ての表の ID の続きを、戻す前の値より先へ進める（何度実行しても同じ）";
        }

        @Override
        public String execute(MigratorContext context) throws MigratorException {
            MigratorEvidence evidence = context.evidence();
            long margin = margin(context.arguments());
            JdbcTarget target = JdbcTarget.of(context);
            String compareHost = context.arguments().optional(COMPARE_HOST);
            JdbcTarget compare = compareHost == null ? null : target.withHost(COMPARE_HOST, compareHost);
            String user = context.environment().required(MigratorEnvironment.USER);
            String password = context.environment().requiredPassword(MigratorEnvironment.PASSWORD);
            evidence.schema("margin", margin);
            evidence.schema("compared", compare != null);

            List<IdCounters.Step> steps;
            Connection connection = null;
            try {
                connection = MigratorConnections.openReadOnly(target, user, password);
                log.info("DB の条件を確かめます（読取りだけ）");
                DatabaseChecks checks = DatabaseChecks.open(connection, KIND, evidence);
                checks.environment(target);
                checks.applicationsStopped();
                String version = latestVersion(connection);
                evidence.schema("latestVersion", version);
                evidence.schema("lastOperationAt", LostRecords.lastOperationAt(connection));
                Map<String, IdCounters.Counter> old = new LinkedHashMap<>();
                if (compare != null) {
                    Connection before = openCompare(compare, user, password, true);
                    try {
                        compared(before, checks.values(), version, target.schema(), evidence);
                        for (IdCounters.Counter counter : IdCounters.read(before)) {
                            old.put(counter.table(), counter);
                        }
                    } finally {
                        MigratorConnections.closeQuietly(before);
                    }
                }
                DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "ID の続きを進める前の条件に合いません。何も変えていません");
                checks.unlocked();
                steps = IdCounters.plan(IdCounters.read(connection), old, margin);
            } catch (SQLException failure) {
                throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                        "DB の条件を確かめる接続が切れました（" + SafeFailure.describe(failure) + "）。何も変えていません");
            } catch (RuntimeException failure) {
                throw DatabaseChecks.unreadable(GROUP, failure);
            } finally {
                MigratorConnections.closeQuietly(connection);
            }

            List<IdCounters.Step> overflow = steps.stream().filter(step -> !step.fits()).toList();
            for (IdCounters.Step step : overflow) {
                evidence.check(GROUP, step.restored().table() + " の進める先が、列の型の上限に収まる", false,
                        "列の型 " + step.restored().dataType() + (step.restored().unsigned() ? " unsigned" : "") + "、上限 "
                                + IdCounters.typeMax(step.restored().dataType(), step.restored().unsigned()) + "、進める先 "
                                + (step.target() == Long.MAX_VALUE ? "上限を越える" : String.valueOf(step.target())),
                        "--" + MARGIN + " を小さくして実行し直すか、証拠の行を製品の提供元へ送ってください");
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "列の型の上限を越える表があります。どの表も変えていません");
            List<IdCounters.Step> changes = steps.stream().filter(IdCounters.Step::change).toList();
            evidence.check(GROUP, "全ての表の進める先が、列の型の上限に収まる", true, steps.size() + " 表（進める表 " + changes.size() + "）");
            evidence.schema("tables", steps.size());
            evidence.schema("changes", changes.size());
            if (!changes.isEmpty()) {
                advance(context, target, user, password, changes);
            }

            evidence.phase(MigratorEvidence.AFTER);
            verify(target, user, password, steps, evidence);
            DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "進めた後の ID の続きが、進める先に届いていない表があります");
            return changes.isEmpty() ? "全ての表の ID の続きが、既に進める先にあります（何も変えていません）"
                    : changes.size() + " 表の ID の続きを進め、全ての表を確かめました";
        }

        private static void advance(MigratorContext context, JdbcTarget target, String user, String password, List<IdCounters.Step> changes)
                throws MigratorException {
            try (MigratorLock lock = MigratorLock.acquire(target, user, password, KIND.lockName())) {
                log.info("lock を取りました（lock の接続 {}）", lock.connectionId());
                advanceLocked(context, () -> {
                    try (Connection check = MigratorConnections.openReadOnly(target, user, password)) {
                        return DatabaseChecks.runningApplications(check);
                    }
                }, () -> MigratorConnections.openForMark(target, user, password), changes);
            }
        }

        /** 接続の失敗を投げてよい供給（lock の後の処理を、接続と app の生存の数え方から切り離して確かめるため）。 */
        @FunctionalInterface
        interface SqlSupplier<T> {
            T get() throws SQLException, MigratorException;
        }

        /**
         * lock を取った後の処理。検査から lock までの間に app が起動していないかを数え直し、起動していれば、変更の接続を開かず、1 つも進めずに止める。
         * 起動していなければ、表ごとに ID の続きを進める。
         *
         * @param running 動いている app の instance の数
         * @param opener  ID の続きを進める接続
         */
        static void advanceLocked(MigratorContext context, SqlSupplier<Long> running, SqlSupplier<Connection> opener, List<IdCounters.Step> changes)
                throws MigratorException {
            MigratorEvidence evidence = context.evidence();
            Connection alter = null;
            int done = 0;
            try {
                if (running.get() != 0) {
                    throw new MigratorException(MigratorExit.TARGET_MISMATCH,
                            "検査の後、ID の続きを進める前に、app が起動しました。app を止めてから実行し直してください。この実行では何も変えていません");
                }
                alter = opener.get();
                context.shutdown().beginChanges();
                evidence.recovery(null, false, true, RERUN);
                log.info("{} 表の ID の続きを進めます", changes.size());
                for (IdCounters.Step step : changes) {
                    if (context.shutdown().stopping()) {
                        throw new MigratorException(MigratorExit.MIGRATION_FAILED, "停止の信号を受けたため、" + done + " 表を進めた所で止めました");
                    }
                    try (Statement statement = alter.createStatement()) {
                        statement.execute(IdCounters.alter(step));
                    }
                    done++;
                }
                log.info("{} 表の ID の続きを進めました", done);
            } catch (SQLException failure) {
                if (!context.shutdown().changesStarted()) {
                    throw new MigratorException(MigratorExit.CONNECTION_FAILED,
                            "ID の続きを進める前に、接続が切れました（" + SafeFailure.describe(failure) + "）。何も変えていません");
                }
                throw new MigratorException(MigratorExit.MIGRATION_FAILED, done + " 表を進めた所で失敗しました（" + SafeFailure.describe(failure) + "）");
            } finally {
                MigratorConnections.closeQuietly(alter);
            }
        }

        private static void verify(JdbcTarget target, String user, String password, List<IdCounters.Step> steps, MigratorEvidence evidence)
                throws MigratorException {
            Connection connection = null;
            try {
                connection = MigratorConnections.openReadOnly(target, user, password);
                Map<String, IdCounters.Counter> now = new LinkedHashMap<>();
                for (IdCounters.Counter counter : IdCounters.read(connection)) {
                    now.put(counter.table(), counter);
                }
                for (IdCounters.Step step : steps) {
                    IdCounters.Counter counter = now.get(step.restored().table());
                    long value = counter == null || counter.next() == null ? 0 : counter.next();
                    evidence.check(GROUP, step.restored().table(), counter != null && value >= step.target(), describe(step, value),
                            "app を起動せず、同じ命令を同じ引数で実行し直してください。それでも合格しない時は、証拠の行を製品の提供元へ送ってください");
                }
            } catch (SQLException | RuntimeException failure) {
                throw new MigratorException(MigratorExit.VERIFICATION_FAILED, "進めた後の ID の続きを確かめられません（" + SafeFailure.describe(failure)
                        + "）。app を起動せず、同じ命令を同じ引数で実行し直してください");
            } finally {
                MigratorConnections.closeQuietly(connection);
            }
        }

        static String describe(IdCounters.Step step, long after) {
            IdCounters.Counter old = step.old();
            return "前 " + step.before() + " → 後 " + after + "（進める先 " + step.target() + "。戻した DB の最大の ID " + text(step.restored().max())
                    + (old == null ? "" : "、古い instance の続き " + text(old.next()) + "・最大の ID " + text(old.max())) + "）";
        }

        private static String text(Long value) {
            return value == null ? "なし" : value.toString();
        }
    }

    /** {@code restore lost-records}。 */
    static final class LostRecordsCommand implements MigratorCommand {

        @Override
        public String name() {
            return "restore lost-records";
        }

        @Override
        public Set<String> options() {
            return Set.of(JdbcTarget.EXPECT_HOST, JdbcTarget.EXPECT_SCHEMA, COMPARE_HOST);
        }

        @Override
        public Set<String> environment() {
            return ENVIRONMENT;
        }

        @Override
        public String usage() {
            return "restore lost-records --expect-host=<戻した DB の host> --expect-schema=<schema> --compare-host=<古い instance の host>\n"
                    + "      古い instance にだけある（戻す時点より後に作られた）登録の ID と、請求書・契約・見積・受注・お問い合わせの番号を一覧にする"
                    + "（どちらも読むだけ）";
        }

        @Override
        public String execute(MigratorContext context) throws MigratorException {
            MigratorEvidence evidence = context.evidence();
            JdbcTarget target = JdbcTarget.of(context);
            JdbcTarget compare = target.withHost(COMPARE_HOST, context.arguments().required(COMPARE_HOST));
            String user = context.environment().required(MigratorEnvironment.USER);
            String password = context.environment().requiredPassword(MigratorEnvironment.PASSWORD);
            Connection restored = null;
            Connection old = null;
            long total = 0;
            try {
                restored = MigratorConnections.openReadOnly(target, user, password);
                DatabaseChecks checks = DatabaseChecks.open(restored, KIND, evidence);
                String database = checks.values().get("database");
                evidence.check(DatabaseChecks.TARGET, "接続した schema が期待した schema と同じ", target.schema().equals(database), database,
                        "接続先と期待の値を確かめてください");
                String version = latestVersion(restored);
                evidence.schema("latestVersion", version);
                evidence.schema("lastOperationAt", LostRecords.lastOperationAt(restored));
                old = openCompare(compare, user, password, false);
                compared(old, checks.values(), version, target.schema(), evidence);
                DatabaseChecks.requirePassed(evidence, MigratorExit.TARGET_MISMATCH, "比べる 2 つの DB が期待と違います。比べていません");
                log.info("古い instance にだけある登録を探します（どちらも読むだけ）");
                Map<String, Object> counts = new LinkedHashMap<>();
                for (LostRecords.Source source : LostRecords.SOURCES) {
                    LostRecords.Found found = LostRecords.compare(source, restored, old);
                    counts.put(source.table(), found.rows().size());
                    total += found.rows().size();
                    report(found, restored, old, evidence);
                }
                evidence.schema("lostRecords", counts);
            } catch (SQLException | RuntimeException failure) {
                throw DatabaseChecks.unreadable(LOST, failure);
            } finally {
                MigratorConnections.closeQuietly(old);
                MigratorConnections.closeQuietly(restored);
            }
            DatabaseChecks.requirePassed(evidence, MigratorExit.VERIFICATION_FAILED, "古い instance にだけある登録を、全ては比べられませんでした");
            return total == 0 ? "見た表に、古い instance にだけある登録はありません" : "古い instance にだけある登録が " + total + " 件あります（一覧は検査の行）";
        }

        /** 1つの表の結果を、検査の行に書く。番号を tenant ごとに振る表は、tenant が 1 つの時だけ番号を出す（2 つ以上なら不合格）。 */
        static void report(LostRecords.Found found, Connection restored, Connection old, MigratorEvidence evidence) throws SQLException {
            LostRecords.Source source = found.source();
            String title = source.title() + "（" + source.use() + "）";
            if (found.missing()) {
                evidence.check(LOST, title + " の表が、どちらの DB にもある", false, "表が無い", "証拠の行を製品の提供元へ送ってください");
                return;
            }
            if (found.tooMany()) {
                evidence.check(LOST, title + " の、古い instance にだけある行が " + LostRecords.MAX_ROWS + " 件以内", false, "越える",
                        "--" + COMPARE_HOST + " が名前を変えて残した古い instance か、戻す時点が正しいかを確かめてください。正しければ製品の提供元へ知らせてください");
                return;
            }
            List<LostRecords.Row> rows = found.rows();
            evidence.check(LOST, title, true, rows.size() + " 件" + (rows.isEmpty() ? ""
                    : "（作成 " + rows.stream().map(LostRecords.Row::createdAt).filter(java.util.Objects::nonNull).min(String::compareTo).orElse("?")
                    + "〜" + rows.stream().map(LostRecords.Row::createdAt).filter(java.util.Objects::nonNull).max(String::compareTo).orElse("?") + "）"));
            if (rows.isEmpty()) {
                return;
            }
            List<String> ranges = LostRecords.ranges(rows.stream().map(LostRecords.Row::id).toList());
            listed(evidence, source.title() + (source.title().matches(".*[A-Za-z]") ? " の ID" : "の ID"), ranges);
            LostRecords.Numbering numbering = source.numbering();
            if (numbering != null && numbering.counter()) {
                long tenants = Math.max(LostRecords.tenants(restored, LostRecords.REQUEST_COUNTER),
                        Math.max(LostRecords.tenants(restored, source.table()), LostRecords.tenants(old, source.table())));
                if (tenants > 1) {
                    evidence.check(LOST, numbering.title() + "を振る tenant が 1 つ", false, tenants + " つ",
                            "番号は tenant ごとに振られるので、この一覧では数えていません（ID の一覧は出ています）。証拠の行を製品の提供元へ送ってください");
                    return;
                }
            }
            if (numbering != null) {
                for (Map.Entry<String, List<String>> group : LostRecords.numbers(numbering, rows).entrySet()) {
                    listed(evidence, numbering.title() + " " + group.getKey(), group.getValue());
                }
                for (String prefix : LostRecords.prefixes(numbering, rows)) {
                    String last = LostRecords.lastNumber(restored, source, prefix);
                    evidence.observe(LOST, numbering.title() + " " + LostRecords.month(numbering, prefix) + "（戻した DB の最後の番号）",
                            last == null ? "無い（app が次に振るのは " + prefix + "0001）" : last + "（app が次に振るのは、この次の番号）");
                }
            }
        }

        /** 一覧を、証拠の行の長さに収まる行に分けて書く（{@link LostRecords#MAX_ITEMS} を越えた分は件数だけ）。 */
        private static void listed(MigratorEvidence evidence, String title, List<String> items) {
            List<String> shown = items.size() > LostRecords.MAX_ITEMS ? items.subList(0, LostRecords.MAX_ITEMS) : items;
            List<String> lines = LostRecords.lines(new ArrayList<>(shown));
            for (int index = 0; index < lines.size(); index++) {
                evidence.observe(LOST, title + (lines.size() > 1 ? "（" + (index + 1) + "/" + lines.size() + "）" : ""), lines.get(index));
            }
            if (items.size() > shown.size()) {
                evidence.observe(LOST, title + "（出していない分）", (items.size() - shown.size()) + " 範囲。製品の提供元へ知らせてください");
            }
        }
    }
}
