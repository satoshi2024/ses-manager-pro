package com.ses.migrator;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

/**
 * DB を過去の時点に戻した後の命令（{@code restore advance-ids}・{@code restore lost-records}）の、DB を使わない部分。進める先の決め方・型の上限・
 * 引数の検査・一覧の形。実 MySQL での実行は {@code RestoreCommandsMySqlTest}。
 */
class RestoreCommandsTest {

    private static final String HOST = "ses-db.abc123.ap-northeast-1.rds.amazonaws.com";
    private static final String OLD = "ses-db-old-20261208.abc123.ap-northeast-1.rds.amazonaws.com";
    private static final String URL = "jdbc:mysql://" + HOST + ":3306/ses_manager_db?sslMode=VERIFY_IDENTITY&serverTimezone=Asia/Tokyo";

    // ---- 命令と引数

    @Test
    void 二つの命令は移行用のimageに並び決めた引数と環境変数だけを受け付ける() {
        Map<String, MigratorCommand> commands = new java.util.LinkedHashMap<>();
        MigratorApplication.commands().forEach(command -> commands.put(command.name(), command));
        assertThat(commands.get("restore advance-ids").options()).containsExactlyInAnyOrder("expect-host", "expect-schema", "compare-host", "margin");
        assertThat(commands.get("restore lost-records").options()).containsExactlyInAnyOrder("expect-host", "expect-schema", "compare-host");
        for (String name : List.of("restore advance-ids", "restore lost-records")) {
            // 移行用の task definition で実行する（DB の管理者・点検の task の値は受け付けない）
            assertThat(commands.get(name).environment()).containsAll(MigratorEnvironment.CONNECTION)
                    .doesNotContain(MigratorEnvironment.MASTER_PASSWORD, MigratorEnvironment.MIGRATOR_PASSWORD);
            assertThat(commands.get(name).usage()).startsWith(name + " ");
        }
    }

    @Test
    void 余裕は省けば1億で決めた範囲の整数だけを受け付ける() throws Exception {
        assertThat(RestoreCommands.margin(arguments())).isEqualTo(100_000_000L).isEqualTo(RestoreCommands.DEFAULT_MARGIN);
        assertThat(RestoreCommands.margin(arguments("--margin=1000"))).isEqualTo(1_000L);
        assertThat(RestoreCommands.margin(arguments("--margin=1000000000"))).isEqualTo(1_000_000_000L);
        // 既定の余裕は、戻せる最も長い期間（35 日）に 1 日 100 万行を足しても越えない
        assertThat(RestoreCommands.DEFAULT_MARGIN).isGreaterThan(35L * 1_000_000L);
    }

    @ParameterizedTest
    @ValueSource(strings = {"999", "1000000001", "0", "-1000", "01000", "1,000", "1e8", "10000000000000000000", "１０００"})
    void 範囲の外か整数でない余裕は接続の前に拒む(String value) {
        MigratorException refused = catchThrowableOfType(MigratorException.class, () -> RestoreCommands.margin(arguments("--margin=" + value)));
        assertThat(refused.exit()).isEqualTo(MigratorExit.USAGE);
    }

    @Test
    void 比べるinstanceは別のhostだけを受け付け接続の条件は同じにする() throws Exception {
        JdbcTarget target = JdbcTarget.parse(URL, HOST, "ses_manager_db");
        JdbcTarget old = target.withHost("compare-host", OLD);
        assertThat(old.url()).isEqualTo(URL.replace(HOST + ":3306", OLD));
        assertThat(old.host()).isEqualTo(OLD);
        assertThat(old.schema()).isEqualTo("ses_manager_db");
        assertThat(target.withHost("compare-host", OLD + ":3307").url()).startsWith("jdbc:mysql://" + OLD + ":3307/ses_manager_db?sslMode=VERIFY_IDENTITY&");
        // 同じ host の別の port は、別の DB
        assertThat(target.withHost("compare-host", HOST + ":3307").url()).contains(HOST + ":3307/");
        for (String same : List.of(HOST, HOST.toUpperCase(), HOST + ":3306")) {
            MigratorException refused = catchThrowableOfType(MigratorException.class, () -> target.withHost("compare-host", same));
            assertThat(refused.exit()).as(same).isEqualTo(MigratorExit.USAGE);
            assertThat(refused.getMessage()).contains("--expect-host と同じです");
        }
        for (String wrong : List.of("user@" + OLD, OLD + "/other", OLD + " ", "-" + OLD, OLD + ":", "jdbc:mysql://" + OLD)) {
            MigratorException refused = catchThrowableOfType(MigratorException.class, () -> target.withHost("compare-host", wrong));
            assertThat(refused.exit()).as(wrong).isEqualTo(MigratorExit.USAGE);
            assertThat(refused.getMessage()).doesNotContain(wrong.strip());
        }
    }

    @Test
    void 一覧の命令は比べるinstanceが無ければ拒む() throws Exception {
        MigratorArguments arguments = MigratorArguments.parse(new String[]{"restore", "lost-records", "--expect-host=" + HOST,
                "--expect-schema=ses_manager_db"});
        MigratorException refused = catchThrowableOfType(MigratorException.class, () -> arguments.required(RestoreCommands.COMPARE_HOST));
        assertThat(refused.exit()).isEqualTo(MigratorExit.USAGE);
        MigratorArguments unknown = MigratorArguments.parse(new String[]{"restore", "lost-records", "--margin=1000"});
        MigratorCommand lost = MigratorApplication.commands().stream().filter(command -> command.name().equals("restore lost-records")).findFirst()
                .orElseThrow();
        assertThat(catchThrowableOfType(MigratorException.class, () -> unknown.allowOnly(lost.options())).exit()).isEqualTo(MigratorExit.USAGE);
    }

    // ---- 進める先

    @Test
    void 進める先は戻したDBと古いinstanceの大きい方に余裕を足し戻したDBの今の続きは使わない() {
        IdCounters.Counter engineer = counter("t_engineer", 11L, 10L);
        // 比べない時: 最大の ID ＋1 に余裕を足す
        IdCounters.Step alone = IdCounters.plan(List.of(engineer), Map.of(), 1_000).get(0);
        assertThat(alone.target()).isEqualTo(1_011L);
        assertThat(alone.fits()).isTrue();
        assertThat(alone.change()).isTrue();
        assertThat(alone.before()).isEqualTo(11L);
        // 比べた時: 古い instance の続き（最大の ID より先へ進んでいることがある）
        IdCounters.Step compared = IdCounters.plan(List.of(engineer), Map.of("t_engineer", counter("t_engineer", 2_000L, 1_500L)), 1_000).get(0);
        assertThat(compared.target()).isEqualTo(3_000L);
        assertThat(compared.old().next()).isEqualTo(2_000L);
        // 古い instance の続きが読めない時は、最大の ID ＋1
        assertThat(IdCounters.plan(List.of(engineer), Map.of("t_engineer", counter("t_engineer", null, 2_500L)), 1_000).get(0).target())
                .isEqualTo(3_501L);
        // 戻した DB の方が大きい（古い instance で行を消した）時は、戻した DB の最大の ID
        assertThat(IdCounters.plan(List.of(counter("t_engineer", 9_001L, 9_000L)), Map.of("t_engineer", counter("t_engineer", 101L, 100L)), 1_000)
                .get(0).target()).isEqualTo(10_001L);
        // 行の無い表は 1 から
        assertThat(IdCounters.plan(List.of(counter("t_empty", 1L, null)), Map.of(), 1_000).get(0).target()).isEqualTo(1_001L);
        // 古い instance に無い表は、比べずに進める
        assertThat(IdCounters.plan(List.of(engineer), Map.of("t_other", counter("t_other", 9_999L, 9_998L)), 1_000).get(0).old()).isNull();
    }

    @Test
    void 何度実行しても同じ先で既に先にある表は変えない() {
        IdCounters.Counter before = counter("t_invoice", 43L, 42L);
        Map<String, IdCounters.Counter> old = Map.of("t_invoice", counter("t_invoice", 51L, 50L));
        IdCounters.Step first = IdCounters.plan(List.of(before), old, 1_000).get(0);
        assertThat(first.change()).isTrue();
        // 進めた後（続きだけが変わる）は、同じ先で、変えない
        IdCounters.Step again = IdCounters.plan(List.of(counter("t_invoice", first.target(), 42L)), old, 1_000).get(0);
        assertThat(again.target()).isEqualTo(first.target());
        assertThat(again.change()).isFalse();
        // 既に先へ進んでいる表（先に大きく進めた等）は、戻さない
        IdCounters.Step ahead = IdCounters.plan(List.of(counter("t_invoice", 999_999L, 42L)), old, 1_000).get(0);
        assertThat(ahead.change()).isFalse();
        assertThat(ahead.target()).isEqualTo(1_051L);
    }

    @Test
    void 列の型の上限を越える表は進めずに知らせる() {
        IdCounters.Step tiny = IdCounters.plan(List.of(new IdCounters.Counter("t_small", "id", "tinyint", false, 21L, 20L)), Map.of(), 1_000).get(0);
        assertThat(tiny.fits()).isFalse();
        assertThat(tiny.change()).isFalse();
        assertThat(IdCounters.plan(List.of(new IdCounters.Counter("t_small", "id", "smallint", true, 21L, 20L)), Map.of(), 1_000).get(0).fits()).isTrue();
        // long を越える足し算は、上限を越えるものとして扱う
        IdCounters.Step huge = IdCounters.plan(List.of(counter("t_huge", null, Long.MAX_VALUE - 10)), Map.of(), 1_000).get(0);
        assertThat(huge.fits()).isFalse();
        assertThat(huge.target()).isEqualTo(Long.MAX_VALUE);
        // 整数でない型は進めない
        assertThat(IdCounters.plan(List.of(new IdCounters.Counter("t_dec", "id", "decimal", false, 2L, 1L)), Map.of(), 1_000).get(0).fits()).isFalse();
        assertThat(IdCounters.typeMax("int", false)).isEqualTo(2_147_483_647L);
        assertThat(IdCounters.typeMax("int", true)).isEqualTo(4_294_967_295L);
        assertThat(IdCounters.typeMax("mediumint", false)).isEqualTo(8_388_607L);
        assertThat(IdCounters.typeMax("BIGINT", true)).isEqualTo(Long.MAX_VALUE);
        assertThat(IdCounters.typeMax(null, false)).isEqualTo(-1L);
    }

    @Test
    void 進める文は決めた形の名前だけを引用符で囲んで書く() {
        IdCounters.Step step = IdCounters.plan(List.of(counter("t_engineer", 11L, 10L)), Map.of(), 1_000).get(0);
        assertThat(IdCounters.alter(step)).isEqualTo("ALTER TABLE `t_engineer` AUTO_INCREMENT = 1011");
        assertThat(IdCounters.quote("flyway_schema_history")).isEqualTo("`flyway_schema_history`");
        for (String wrong : List.of("t`x", "t x", "t;DROP", "", "a".repeat(65), "表")) {
            assertThat(catchThrowableOfType(IllegalArgumentException.class, () -> IdCounters.quote(wrong))).as(wrong).isNotNull();
        }
        assertThat(catchThrowableOfType(IllegalArgumentException.class, () -> IdCounters.quote(null))).isNotNull();
    }

    @Test
    void 証拠の行は前と後と進める先を書く() {
        IdCounters.Step step = IdCounters.plan(List.of(counter("t_engineer", 11L, 10L)), Map.of("t_engineer", counter("t_engineer", 2_000L, 1_999L)),
                1_000).get(0);
        assertThat(RestoreCommands.AdvanceIds.describe(step, 3_000L))
                .isEqualTo("前 11 → 後 3000（進める先 3000。戻した DB の最大の ID 10、古い instance の続き 2000・最大の ID 1999）");
        IdCounters.Step empty = IdCounters.plan(List.of(counter("t_empty", null, null)), Map.of(), 1_000).get(0);
        assertThat(RestoreCommands.AdvanceIds.describe(empty, 1_001L)).isEqualTo("前 0 → 後 1001（進める先 1001。戻した DB の最大の ID なし）");
    }

    // ---- 一覧の形

    @Test
    void 続くIDは範囲にまとめる() {
        assertThat(LostRecords.ranges(List.of(1L, 2L, 3L, 5L, 7L, 8L))).containsExactly("1〜3", "5", "7〜8");
        assertThat(LostRecords.ranges(List.of(42L))).containsExactly("42");
        assertThat(LostRecords.ranges(List.of())).isEmpty();
    }

    @Test
    void 請求書の番号は番号の月と状態ごとにまとめ取り消した物を分ける() {
        List<LostRecords.Row> rows = List.of(
                invoice(1, "INV-202612-0042", "送付済", false), invoice(2, "INV-202612-0043", "送付済", false),
                invoice(3, "INV-202612-0045", "送付済", false), invoice(4, "INV-202612-0044", "未送付", false),
                invoice(5, "INV-202611-0010", "送付済", true), invoice(6, "X-1", "送付済", false), invoice(7, null, null, false));
        Map<String, List<String>> groups = LostRecords.invoiceNumbers(rows);
        assertThat(groups).containsExactly(
                Map.entry("2026-11（送付済・取消）", List.of("INV-202611-0010")),
                Map.entry("2026-12（未送付）", List.of("INV-202612-0044")),
                Map.entry("2026-12（送付済）", List.of("INV-202612-0042〜0043", "INV-202612-0045")),
                Map.entry("（形の違う番号）", List.of("X-1", "（番号なし）")));
        assertThat(LostRecords.invoicePrefixes(rows)).containsExactly("INV-202611-", "INV-202612-");
    }

    @Test
    void 一覧は証拠の行の長さに収まる行に分け全ての項目を順に書く() {
        List<String> items = new ArrayList<>(IntStream.range(0, 400).mapToObj(index -> "INV-202612-" + String.format("%04d", index)).toList());
        List<String> lines = LostRecords.lines(items);
        assertThat(lines).hasSizeGreaterThan(1).allSatisfy(line -> assertThat(line.length()).isLessThanOrEqualTo(LostRecords.MAX_LINE));
        assertThat(String.join("、", lines).split("、")).containsExactlyElementsOf(items);
        assertThat(LostRecords.MAX_LINE).isLessThan(1_200);
        assertThat(LostRecords.lines(List.of())).isEmpty();
    }

    @Test
    void 一覧に読む表は外へ出たIDを持つ表で氏名などは読まない() {
        assertThat(LostRecords.SOURCES).extracting(LostRecords.Source::table).containsExactly("t_engineer", "t_candidate", "sys_user",
                "t_bp_availability", "m_customer", "t_project", "t_contract", "t_invoice");
        assertThat(Set.copyOf(LostRecords.SOURCES.stream().map(LostRecords.Source::table).toList())).hasSize(LostRecords.SOURCES.size());
    }

    // ---- 部品

    private static MigratorArguments arguments(String... options) throws MigratorException {
        List<String> all = new ArrayList<>(List.of("restore", "advance-ids", "--expect-host=" + HOST, "--expect-schema=ses_manager_db"));
        all.addAll(List.of(options));
        return MigratorArguments.parse(all.toArray(String[]::new));
    }

    private static IdCounters.Counter counter(String table, Long next, Long max) {
        return new IdCounters.Counter(table, "id", "bigint", false, next, max);
    }

    private static LostRecords.Row invoice(long id, String number, String status, boolean deleted) {
        return new LostRecords.Row(id, "2026-12-08 10:20:00", number, status, deleted);
    }
}
