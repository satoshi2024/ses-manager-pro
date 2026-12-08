package com.ses.migrator;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 古い instance にだけある登録を探す処理（{@link LostRecords#compare}）を、試験の application と同じ schema の 2 つの H2 で確かめる。戻した DB と
 * 古い instance を 1 つずつに見立てる。
 */
class LostRecordsTest {

    private static final LostRecords.Source ENGINEERS = LostRecords.SOURCES.get(0);
    private static final LostRecords.Source INVOICES = source(LostRecords.INVOICES);
    private static final List<String> NUMBERED = List.of("t_invoice", "t_contract", "t_quotation", "t_sales_order", "t_service_request",
            LostRecords.REQUEST_COUNTER);

    private UploadsTestDatabase restored;
    private UploadsTestDatabase old;

    @BeforeEach
    void 二つのDBを作る() throws Exception {
        restored = UploadsTestDatabase.create();
        old = UploadsTestDatabase.create();
        for (UploadsTestDatabase database : List.of(restored, old)) {
            database.sql("DELETE FROM t_engineer");
            for (String table : NUMBERED) {
                database.sql("DELETE FROM " + table);
            }
        }
    }

    @AfterEach
    void 閉じる() throws Exception {
        restored.close();
        old.close();
    }

    @Test
    void 古いinstanceにだけある行を戻す時点の直前に始まった物も含めて見つける() throws Exception {
        for (long id : new long[]{5001, 5002, 5003, 5005}) {
            engineer(restored, id);
        }
        for (long id : new long[]{5001, 5002, 5003, 5004, 5005, 5006, 5007, 5009}) {
            engineer(old, id);
        }
        LostRecords.Found found = LostRecords.compare(ENGINEERS, restored.connection(), old.connection());
        assertThat(found.missing()).isFalse();
        assertThat(found.tooMany()).isFalse();
        // 5004 は戻した DB の最大の ID より前（戻す時点の直前に始まり、後で確定した登録）
        assertThat(found.rows()).extracting(LostRecords.Row::id).containsExactly(5004L, 5006L, 5007L, 5009L);
        assertThat(found.rows()).allSatisfy(row -> {
            assertThat(row.createdAt()).startsWith("2026-12-08 10:");
            assertThat(row.number()).isNull();
        });
        assertThat(LostRecords.ranges(found.rows().stream().map(LostRecords.Row::id).toList())).containsExactly("5004", "5006〜5007", "5009");
    }

    @Test
    void 戻したDBにだけある行と古いinstanceの行が無い表は一覧に出さない() throws Exception {
        engineer(restored, 7001);
        assertThat(LostRecords.compare(ENGINEERS, restored.connection(), old.connection()).rows()).isEmpty();
        engineer(old, 7001);
        assertThat(LostRecords.compare(ENGINEERS, restored.connection(), old.connection()).rows()).isEmpty();
    }

    @Test
    void 請求書は番号と状態と取消を読み戻したDBの最後の番号を引ける() throws Exception {
        invoice(restored, 8001, "INV-202612-0001", "送付済", 0);
        invoice(restored, 8002, "INV-202612-0002", "未送付", 0);
        invoice(old, 8001, "INV-202612-0001", "送付済", 0);
        invoice(old, 8002, "INV-202612-0002", "未送付", 0);
        invoice(old, 8003, "INV-202612-0003", "送付済", 0);
        invoice(old, 8004, "INV-202612-0004", "送付済", 1);
        invoice(old, 8005, "INV-202701-0001", "送付済", 0);
        LostRecords.Found found = LostRecords.compare(INVOICES, restored.connection(), old.connection());
        assertThat(found.rows()).extracting(LostRecords.Row::id).containsExactly(8003L, 8004L, 8005L);
        Map<String, List<String>> groups = LostRecords.numbers(LostRecords.INVOICE_NO, found.rows());
        assertThat(groups).containsExactly(
                Map.entry("2026-12（送付済・取消）", List.of("INV-202612-0004")),
                Map.entry("2026-12（送付済）", List.of("INV-202612-0003")),
                Map.entry("2027-01（送付済）", List.of("INV-202701-0001")));
        assertThat(LostRecords.lastNumber(restored.connection(), INVOICES, "INV-202612-")).isEqualTo("INV-202612-0002");
        assertThat(LostRecords.lastNumber(restored.connection(), INVOICES, "INV-202701-")).isNull();
    }

    @Test
    void 契約と見積と受注は番号と状態と削除を読み戻したDBの最後の番号を削除した物も含めて引く() throws Exception {
        contract(restored, 9001, "C-202612-0001", "稼動中", 0);
        contract(restored, 9002, "C-202612-0002", "準備中", 1);
        contract(old, 9001, "C-202612-0001", "稼動中", 0);
        contract(old, 9002, "C-202612-0002", "準備中", 1);
        contract(old, 9003, "C-202612-0003", "準備中", 0);
        contract(old, 9004, "C-202701-0001", "準備中", 0);
        LostRecords.Source contracts = source("t_contract");
        LostRecords.Found found = LostRecords.compare(contracts, restored.connection(), old.connection());
        assertThat(found.rows()).extracting(LostRecords.Row::id).containsExactly(9003L, 9004L);
        assertThat(LostRecords.numbers(LostRecords.CONTRACT_NO, found.rows())).containsExactly(
                Map.entry("2026-12（準備中）", List.of("C-202612-0003")),
                Map.entry("2027-01（準備中）", List.of("C-202701-0001")));
        // 削除した 0002 も、app は使った番号として数える
        assertThat(LostRecords.lastNumber(restored.connection(), contracts, "C-202612-")).isEqualTo("C-202612-0002");
        assertThat(LostRecords.lastNumber(restored.connection(), contracts, "C-202701-")).isNull();

        quotation(restored, 9101, "Q-202612-0030", "提出済", 0);
        quotation(old, 9101, "Q-202612-0030", "提出済", 0);
        quotation(old, 9102, "Q-202612-0031", "提出済", 0);
        quotation(old, 9103, "Q-202612-0032", "下書き", 1);
        LostRecords.Source quotations = source("t_quotation");
        LostRecords.Found quoted = LostRecords.compare(quotations, restored.connection(), old.connection());
        assertThat(LostRecords.numbers(LostRecords.QUOTATION_NO, quoted.rows())).containsExactly(
                Map.entry("2026-12（下書き・削除）", List.of("Q-202612-0032")),
                Map.entry("2026-12（提出済）", List.of("Q-202612-0031")));
        assertThat(LostRecords.lastNumber(restored.connection(), quotations, "Q-202612-")).isEqualTo("Q-202612-0030");

        order(old, 9201, "O-202612-0001", "受領確認");
        LostRecords.Source orders = source("t_sales_order");
        LostRecords.Found ordered = LostRecords.compare(orders, restored.connection(), old.connection());
        assertThat(LostRecords.numbers(LostRecords.ORDER_NO, ordered.rows())).containsExactly(Map.entry("2026-12（受領確認）", List.of("O-202612-0001")));
        assertThat(LostRecords.lastNumber(restored.connection(), orders, "O-202612-")).isNull();
    }

    /**
     * 一覧の「戻した DB の最後の番号」は、app が次の番号を振る時に引く最後の番号と同じでなければならない（違えば、手順書の「app が次に振るのは、
     * この次の番号」が外れる）。app の採番の SQL（mapper の {@code @Select}）をそのまま同じ DB で流し、{@link LostRecords#lastNumber} と比べる。
     * 契約の番号は画面と API から手で入れられるので、頭の後が 4 桁の数字でない番号と論理削除した番号も入れておく。
     */
    @Test
    void 最後の番号を引く範囲はappの採番のSQLと同じ() throws Exception {
        contract(restored, 9401, "C-202612-0001", "稼動中", 0);
        contract(restored, 9402, "C-202612-0002", "準備中", 1);
        contract(restored, 9403, "C-202612-ABC", "準備中", 0);
        contract(restored, 9404, "C-202612-0A01", "準備中", 0);
        contract(restored, 9405, "C-202612-0009x", "準備中", 0);
        contract(restored, 9406, "C-202612-00010", "準備中", 0);
        contract(restored, 9407, "C-202701-XYZ", "準備中", 0);
        // 全角の数字の番号は、app が入口で半角に正規化するので新しくはできない。古い DB に残っていても app と同じく数えない
        contract(restored, 9408, "C-202612-０００５", "準備中", 0);
        invoice(restored, 9411, "INV-202612-0003", "送付済", 0);
        invoice(restored, 9412, "INV-202612-0004", "送付済", 1);
        quotation(restored, 9421, "Q-202612-0005", "提出済", 0);
        quotation(restored, 9422, "Q-202612-0006", "下書き", 1);
        order(restored, 9431, "O-202612-0007", "受領確認");

        Map<LostRecords.Source, java.lang.reflect.Method> appSql = Map.of(
                source("t_contract"), com.ses.mapper.ContractMapper.class.getMethod("selectMaxContractNoIncludingDeleted", String.class),
                INVOICES, com.ses.mapper.InvoiceMapper.class.getMethod("selectMaxInvoiceNoIncludingDeleted", String.class),
                source("t_quotation"), com.ses.mapper.QuotationMapper.class.getMethod("selectMaxQuotationNoIncludingDeleted", String.class),
                source("t_sales_order"), com.ses.mapper.SalesOrderMapper.class.getMethod("selectMaxOrderNo", String.class));
        for (Map.Entry<LostRecords.Source, java.lang.reflect.Method> entry : appSql.entrySet()) {
            String head = entry.getKey().numbering().head();
            String sql = String.join(" ", entry.getValue().getAnnotation(org.apache.ibatis.annotations.Select.class).value());
            for (String prefix : List.of(head + "-202612-", head + "-202701-", head + "-202702-")) {
                assertThat(LostRecords.lastNumber(restored.connection(), entry.getKey(), prefix))
                        .as("%s の最後の番号", prefix)
                        .isEqualTo(appLastNumber(sql, prefix));
            }
        }
        // 契約は、形の違う番号（ABC・0A01・0009x・00010・XYZ・全角の数字）を数えず、論理削除した 0002 を数える
        assertThat(LostRecords.lastNumber(restored.connection(), source("t_contract"), "C-202612-")).isEqualTo("C-202612-0002");
        assertThat(LostRecords.lastNumber(restored.connection(), source("t_contract"), "C-202701-")).isNull();
        assertThat(LostRecords.lastNumber(restored.connection(), INVOICES, "INV-202612-")).isEqualTo("INV-202612-0004");
    }

    /** app の採番の SQL を、MyBatis と同じく {@code #{prefix}} を bind して流す。 */
    private String appLastNumber(String sql, String prefix) throws Exception {
        String bound = sql.replace("#{prefix}", "?");
        int parameters = bound.length() - bound.replace("?", "").length();
        try (java.sql.PreparedStatement statement = restored.connection().prepareStatement(bound)) {
            for (int index = 1; index <= parameters; index++) {
                statement.setString(index, prefix);
            }
            try (java.sql.ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        }
    }

    @Test
    void お問い合わせの番号は月だけでまとめ戻したDBの最後の番号を月ごとの採番の表から引く() throws Exception {
        request(restored, 9301, "REQ-202612-0001");
        request(restored, 9302, "REQ-202612-0002");
        restored.sql("INSERT INTO " + LostRecords.REQUEST_COUNTER + " (tenant_id, request_month, last_number) VALUES ('default', '202612', 2)");
        restored.sql("INSERT INTO " + LostRecords.REQUEST_COUNTER + " (tenant_id, request_month, last_number) VALUES ('default', '202701', 0)");
        request(old, 9301, "REQ-202612-0001");
        request(old, 9302, "REQ-202612-0002");
        request(old, 9303, "REQ-202612-0003");
        request(old, 9304, "REQ-202612-0004");
        request(old, 9305, "REQ-202701-0001");
        LostRecords.Source requests = source("t_service_request");
        LostRecords.Found found = LostRecords.compare(requests, restored.connection(), old.connection());
        assertThat(found.rows()).extracting(LostRecords.Row::id).containsExactly(9303L, 9304L, 9305L);
        assertThat(found.rows()).allSatisfy(row -> assertThat(row.status()).isNull());
        assertThat(LostRecords.numbers(LostRecords.REQUEST_NO, found.rows())).containsExactly(
                Map.entry("2026-12", List.of("REQ-202612-0003〜0004")),
                Map.entry("2027-01", List.of("REQ-202701-0001")));
        assertThat(LostRecords.lastNumber(restored.connection(), requests, "REQ-202612-")).isEqualTo("REQ-202612-0002");
        // 採番の行が 0 か無ければ、その月はまだ振っていない
        assertThat(LostRecords.lastNumber(restored.connection(), requests, "REQ-202701-")).isNull();
        assertThat(LostRecords.lastNumber(restored.connection(), requests, "REQ-202702-")).isNull();
    }

    @Test
    void お問い合わせの番号はtenantが1つの時だけ出し2つ以上なら数えずに不合格にする() throws Exception {
        request(restored, 9301, "REQ-202612-0001");
        restored.sql("INSERT INTO " + LostRecords.REQUEST_COUNTER + " (tenant_id, request_month, last_number) VALUES ('default', '202612', 1)");
        request(old, 9301, "REQ-202612-0001");
        request(old, 9302, "REQ-202612-0002");
        LostRecords.Source requests = source("t_service_request");

        List<String> single = new ArrayList<>();
        MigratorEvidence one = evidence(single);
        RestoreCommands.LostRecordsCommand.report(LostRecords.compare(requests, restored.connection(), old.connection()), restored.connection(),
                old.connection(), one);
        assertThat(one.failedChecks()).isEmpty();
        assertThat(String.join(System.lineSeparator(), single)).contains("お問い合わせの番号 2026-12", "REQ-202612-0002",
                "REQ-202612-0001（app が次に振るのは、この次の番号）");

        // 古い instance で別の tenant の行が増えた（採番の表は tenant ごとなので、DB 全体の最大では数えられない）
        old.sql("INSERT INTO t_service_request (id, tenant_id, request_no, customer_id, category, priority, channel, subject, description, created_at) "
                + "VALUES (9303, 'other', 'REQ-202612-0001', 2, 'OTHER', 'P3', 'PORTAL', '件名は読まない', '本文は読まない', TIMESTAMP '2026-12-08 10:44:00')");
        List<String> two = new ArrayList<>();
        MigratorEvidence refused = evidence(two);
        RestoreCommands.LostRecordsCommand.report(LostRecords.compare(requests, restored.connection(), old.connection()), restored.connection(),
                old.connection(), refused);
        assertThat(refused.failedChecks()).extracting(MigratorEvidence.Check::title).containsExactly("お問い合わせの番号を振る tenant が 1 つ");
        assertThat(String.join(System.lineSeparator(), two)).contains("お問い合わせの ID", "2 つ").doesNotContain("お問い合わせの番号 2026-12", "件名は読まない");

        // 戻した DB の採番の表に tenant が 2 つある時も同じ
        old.sql("DELETE FROM t_service_request WHERE id = 9303");
        restored.sql("INSERT INTO " + LostRecords.REQUEST_COUNTER + " (tenant_id, request_month, last_number) VALUES ('other', '202612', 5)");
        assertThat(LostRecords.tenants(restored.connection(), LostRecords.REQUEST_COUNTER)).isEqualTo(2);
        MigratorEvidence counter = evidence(new ArrayList<>());
        RestoreCommands.LostRecordsCommand.report(LostRecords.compare(requests, restored.connection(), old.connection()), restored.connection(),
                old.connection(), counter);
        assertThat(counter.failedChecks()).extracting(MigratorEvidence.Check::title).containsExactly("お問い合わせの番号を振る tenant が 1 つ");
    }

    @Test
    void 表が無ければ無いと返し最後の操作の時刻は操作の記録から読む() throws Exception {
        old.sql("DROP TABLE t_candidate");
        LostRecords.Source candidates = LostRecords.SOURCES.stream().filter(source -> source.table().equals("t_candidate")).findFirst().orElseThrow();
        LostRecords.Found found = LostRecords.compare(candidates, restored.connection(), old.connection());
        assertThat(found.missing()).isTrue();
        assertThat(found.rows()).isEmpty();
        restored.sql("DELETE FROM t_audit_log");
        assertThat(LostRecords.lastOperationAt(restored.connection())).isNull();
    }

    private static MigratorEvidence evidence(List<String> output) {
        return new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, output::add);
    }

    private static LostRecords.Source source(String table) {
        return LostRecords.SOURCES.stream().filter(source -> source.table().equals(table)).findFirst().orElseThrow();
    }

    private static void contract(UploadsTestDatabase database, long id, String number, String status, int deleted) throws Exception {
        database.sql("INSERT INTO t_contract (id, contract_no, engineer_id, project_id, customer_id, contract_type, start_date, selling_price, "
                + "cost_price, status, deleted_flag, created_at) VALUES (" + id + ", '" + number + "', 1, 1, 1, '準委任', DATE '"
                + number.substring(2, 6) + "-" + number.substring(6, 8) + "-01', 100, 50, '" + status + "', " + deleted
                + ", TIMESTAMP '2026-12-08 10:40:00')");
    }

    private static void quotation(UploadsTestDatabase database, long id, String number, String status, int deleted) throws Exception {
        database.sql("INSERT INTO t_quotation (id, quotation_no, customer_id, title, unit_price, status, deleted_flag, created_at) VALUES (" + id
                + ", '" + number + "', 1, '件名は読まない', 100, '" + status + "', " + deleted + ", TIMESTAMP '2026-12-08 10:41:00')");
    }

    private static void order(UploadsTestDatabase database, long id, String number, String status) throws Exception {
        database.sql("INSERT INTO t_sales_order (id, order_no, customer_id, order_date, status, created_at) VALUES (" + id + ", '" + number
                + "', 1, DATE '2026-12-08', '" + status + "', TIMESTAMP '2026-12-08 10:42:00')");
    }

    private static void request(UploadsTestDatabase database, long id, String number) throws Exception {
        database.sql("INSERT INTO t_service_request (id, request_no, customer_id, category, priority, channel, subject, description, created_at) "
                + "VALUES (" + id + ", '" + number + "', 1, 'OTHER', 'P3', 'PORTAL', '件名は読まない', '本文は読まない', TIMESTAMP '2026-12-08 10:43:00')");
    }

    private static void engineer(UploadsTestDatabase database, long id) throws Exception {
        database.sql("INSERT INTO t_engineer (id, full_name, employment_type, created_at) VALUES (" + id + ", '氏名は読まない', '正社員', "
                + "TIMESTAMP '2026-12-08 10:" + String.format("%02d", id % 60) + ":00')");
    }

    private static void invoice(UploadsTestDatabase database, long id, String number, String status, int deleted) throws Exception {
        database.sql("INSERT INTO t_invoice (id, invoice_no, customer_id, billing_month, subtotal, tax, total, status, deleted_flag, created_at) VALUES ("
                + id + ", '" + number + "', 1, '" + number.substring(4, 8) + "-" + number.substring(8, 10) + "', 100, 10, 110, '" + status + "', "
                + deleted + ", TIMESTAMP '2026-12-08 10:30:00')");
    }
}
