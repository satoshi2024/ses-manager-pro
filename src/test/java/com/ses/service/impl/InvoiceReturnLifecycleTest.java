package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Invoice;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.InvoiceService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 返還・取消・再請求の状態遷移と二重請求防止（#824 / PR #832 レビュー対応）。
 * 実DB（H2）で請求生成→送付→返還→再請求→返還取消の可否を通しで検証する。
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_CLASS)
@Sql(scripts = "/sql/engineer-schema-h2.sql")
@com.ses.test.EnableDefaultTenantTestContext
class InvoiceReturnLifecycleTest {

    @Autowired InvoiceService invoiceService;
    @Autowired InvoiceMapper invoiceMapper;
    @Autowired JdbcTemplate jdbcTemplate;

    private long customerId;
    private long workRecordId;

    @BeforeEach
    void setUp() {
        String suffix = "-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO m_customer (tenant_id, company_name, trust_level, deleted_flag)"
                + " VALUES ('default', ?, 'B', 0)", "返還顧客" + suffix);
        customerId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_customer WHERE company_name = ?", Long.class, "返還顧客" + suffix);
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, initial_name, employment_type, status)"
                + " VALUES ('default', ?, 'Y.T', '正社員', 'Bench')", "返還要員" + suffix);
        long engineerId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "返還要員" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status) VALUES (?, ?, '募集中')",
                "返還案件" + suffix, customerId);
        long projectId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "返還案件" + suffix);
        // 現在単価600,000・精算幅140〜180hの検収不要契約。
        jdbcTemplate.update(
                "INSERT INTO t_contract (tenant_id, contract_no, engineer_id, project_id, customer_id, start_date,"
                        + " selling_price, cost_price, settlement_hours_min, settlement_hours_max, status,"
                        + " acceptance_required, acceptance_exemption_reason)"
                        + " VALUES ('default', ?, ?, ?, ?, '2026-01-01', 600000, 300000, 140, 180, '稼動中',"
                        + " 0, '検収不要特約')",
                "RET-C" + suffix, engineerId, projectId, customerId);
        long contractId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE contract_no = ?", Long.class, "RET-C" + suffix);
        // 実績保存時の適用単価550,000・実績190h（超過10h）・billingAmount 583,333。
        // 現在単価600,000で引き直すと明細合計がずれるケース（レビュー指摘の再現条件）。
        jdbcTemplate.update(
                "INSERT INTO t_work_record (contract_id, work_month, actual_hours, billing_amount,"
                        + " applied_selling_price, over_hours, over_unit_price, status)"
                        + " VALUES (?, '2026-07', 190.00, 583333, 550000, 10.00, 3055.56, '確定')",
                contractId);
        workRecordId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_work_record WHERE contract_id = ? AND work_month = '2026-07'",
                Long.class, contractId);
    }

    private java.time.LocalDate paidDateOf(long invoiceId) {
        return jdbcTemplate.queryForObject(
                "SELECT paid_date FROM t_invoice WHERE id = ?",
                java.time.LocalDate.class, invoiceId);
    }

    private String statusOf(long invoiceId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM t_invoice WHERE id = ?", String.class, invoiceId);
    }

    private Long claimOf(long invoiceId) {
        return jdbcTemplate.queryForObject(
                "SELECT active_work_record_id FROM t_invoice_item"
                        + " WHERE invoice_id = ? AND line_type = 'BASE'",
                Long.class, invoiceId);
    }


    private long itemIdOf(long invoiceId, String lineType) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_invoice_item WHERE invoice_id = ? AND line_type = ?",
                Long.class, invoiceId, lineType);
    }

    private com.ses.dto.invoice.InvoiceReturnRequest returnLines(
            long itemId, long amount) {
        var request = new com.ses.dto.invoice.InvoiceReturnRequest();
        var line = new com.ses.dto.invoice.InvoiceReturnRequest.Line();
        line.setOriginalItemId(itemId);
        line.setAmount(BigDecimal.valueOf(amount));
        request.setLines(java.util.List.of(line));
        return request;
    }

    @Test
    @DisplayName("明細合計はbillingAmountに一致し、基本行だけが請求権を持つ")
    void generate_amountMatchesBillingAmountAndClaimOnBaseOnly() {
        Invoice invoice = invoiceService.generate(customerId, "2026-07");

        assertEquals(0, new BigDecimal("583333").compareTo(invoice.getSubtotal()));
        BigDecimal itemSum = jdbcTemplate.queryForObject(
                "SELECT SUM(amount) FROM t_invoice_item WHERE invoice_id = ?",
                BigDecimal.class, invoice.getId());
        assertEquals(0, new BigDecimal("583333").compareTo(itemSum));
        assertEquals(workRecordId, claimOf(invoice.getId()));
        assertNull(jdbcTemplate.queryForObject(
                "SELECT active_work_record_id FROM t_invoice_item"
                        + " WHERE invoice_id = ? AND line_type = 'OVER'",
                Long.class, invoice.getId()));
        // 請求済みの実績は未請求抽出に出ない。
        assertTrue(invoiceMapper.selectUnbilledWorkRecords(customerId, "2026-07").isEmpty());
    }

    @Test
    @DisplayName("返還→再請求→返還取消の可否が状態遷移どおりに働く")
    void returnRebillAndVoidReturnLifecycle() {
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);

        Invoice returned = invoiceService.createReturnInvoice(original.getId(), null);
        assertEquals("RETURN", returned.getInvoiceType());
        assertNull(returned.getDueDate());
        assertEquals(0, original.getTotal().negate().compareTo(returned.getTotal()));
        // 原請求書は返還済へ閉じ、請求権が解放されて実績が未請求へ戻る。
        assertEquals("返還済", statusOf(original.getId()));
        assertNull(claimOf(original.getId()));
        assertEquals(1, invoiceMapper.selectUnbilledWorkRecords(customerId, "2026-07").size());

        // 同じ原請求書への返還は2枚目を出せない。
        assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(original.getId(), null));

        // 訂正後の再請求ができる。
        Invoice rebilled = invoiceService.generate(customerId, "2026-07");
        assertEquals(workRecordId, claimOf(rebilled.getId()));

        // 再請求済みのまま返還請求書を取り消すと二重請求になるため拒否する。
        BusinessException blocked = assertThrows(BusinessException.class,
                () -> invoiceService.voidInvoice(returned.getId()));
        assertEquals(409, blocked.getCode());
        assertEquals("返還済", statusOf(original.getId()));

        // 再請求した請求書（未送付）を先に取り消せば、返還取消で原請求書が戻る。
        invoiceService.voidInvoice(rebilled.getId());
        invoiceService.voidInvoice(returned.getId());
        assertEquals("送付済", statusOf(original.getId()));
        assertEquals(workRecordId, claimOf(original.getId()));
        assertTrue(invoiceMapper.selectUnbilledWorkRecords(customerId, "2026-07").isEmpty());

        // 返還取消後は返還を出し直せる（生成列の一意制約が解放されている）。
        Invoice returnedAgain = invoiceService.createReturnInvoice(original.getId(), null);
        assertEquals("RETURN", returnedAgain.getInvoiceType());
        assertEquals("返還済", statusOf(original.getId()));
    }

    @Test
    @DisplayName("請求権の一意制約がDBで二重請求を止める（返還の累計上限はサービスが検証する）")
    void databaseConstraintsBlockDoubleBillingAndDoubleReturn() {
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);
        Invoice returned = invoiceService.createReturnInvoice(original.getId(), null);
        Invoice rebilled = invoiceService.generate(customerId, "2026-07");

        // 別の請求書の明細へ同じ請求権を付けられない。
        assertThrows(DataIntegrityViolationException.class, () -> jdbcTemplate.update(
                "INSERT INTO t_invoice_item (invoice_id, work_record_id, active_work_record_id,"
                        + " line_type, amount) VALUES (?, ?, ?, 'BASE', 1)",
                original.getId(), workRecordId, workRecordId));
        // 部分返還（#858-10）のため同じ原請求書への返還請求書は複数枚作れる。
        // 累計が原明細を超えないことは原請求書行ロック下のサービス検証が正本で、
        // DBの一意制約（V230）では止めない（V239で撤去）。
        jdbcTemplate.update(
                "INSERT INTO t_invoice (invoice_no, customer_id, billing_month, subtotal, tax, total,"
                        + " status, invoice_type, original_invoice_id, deleted_flag)"
                        + " VALUES (?, ?, '2026-08', -1, 0, -1, '未送付', 'RETURN', ?, 0)",
                "RET-DUP-" + System.nanoTime(), customerId, original.getId());
        // 返還請求書自体は請求権を持たない。
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_invoice_item WHERE invoice_id = ?"
                        + " AND active_work_record_id IS NOT NULL",
                Integer.class, returned.getId()));
        assertEquals(workRecordId, claimOf(rebilled.getId()));
    }

    @Test
    @DisplayName("部分返還は一部返還となり、累計上限・入金上限・残額返還・取消復帰が働く")
    void partialReturnLifecycle() {
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);
        long baseItemId = itemIdOf(original.getId(), "BASE");

        // 基本行550,000のうち100,000だけ返還する。
        Invoice partial = invoiceService.createReturnInvoice(
                original.getId(), returnLines(baseItemId, 100000));
        assertEquals(0, new BigDecimal("-110000").compareTo(partial.getTotal()));
        assertEquals("一部返還", statusOf(original.getId()));
        // 実績・請求権は原請求書に残り、未請求へは戻らない。
        assertEquals(workRecordId, claimOf(original.getId()));
        assertTrue(invoiceMapper.selectUnbilledWorkRecords(customerId, "2026-07").isEmpty());

        // 累計が原明細を超える返還は拒否する（100,000+500,000 > 550,000）。
        BusinessException exceeds = assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(
                        original.getId(), returnLines(baseItemId, 500000)));
        assertEquals(409, exceeds.getCode());

        // 入金は実効請求額（原請求額-110,000）まで。超える入金は拒否する。
        var overPay = new com.ses.dto.invoice.InvoicePaymentCreateRequest();
        overPay.setPaidDate(java.time.LocalDate.now());
        overPay.setAmount(original.getTotal());
        assertThrows(BusinessException.class,
                () -> invoiceService.addPayment(original.getId(), overPay));
        var pay = new com.ses.dto.invoice.InvoicePaymentCreateRequest();
        pay.setPaidDate(java.time.LocalDate.now());
        pay.setAmount(original.getTotal().subtract(new BigDecimal("110000")));
        invoiceService.addPayment(original.getId(), pay);
        assertEquals("入金済", statusOf(original.getId()));

        // 残額全額（lines省略）で全額返還になり、請求権が解放される。
        Invoice rest = invoiceService.createReturnInvoice(original.getId(), null);
        assertEquals("返還済", statusOf(original.getId()));
        assertNull(claimOf(original.getId()));
        // 返還合計は原請求額と一致する（税の残差吸収を含む）。
        assertEquals(0, original.getTotal().negate()
                .compareTo(partial.getTotal().add(rest.getTotal())));
    }

    @Test
    @DisplayName("控除行のある実績は基本行だけの返還でも控除後純額を超えられない（#1700）")
    void partialReturnCappedByWorkRecordNetAmount() {
        // 実績1: 基本600,000＋控除-37,500＝請求562,500。
        jdbcTemplate.update(
                "UPDATE t_work_record SET actual_hours = 130.00, billing_amount = 562500,"
                        + " applied_selling_price = 600000, over_hours = NULL, over_unit_price = NULL,"
                        + " under_hours = 10.00, under_unit_price = 3750 WHERE id = ?",
                workRecordId);
        // 実績2（別契約600,000）も同じ請求書に載せる。請求書全体の実効請求額は
        // 正のままになるため、全体検証だけでは実績1の純額超返還を止められない。
        String suffix = "-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, initial_name, employment_type, status)"
                + " VALUES ('default', ?, 'Y.T', '正社員', 'Bench')", "返還要員2" + suffix);
        long engineerId2 = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer WHERE full_name = ?", Long.class, "返還要員2" + suffix);
        jdbcTemplate.update("INSERT INTO t_project (project_name, customer_id, status) VALUES (?, ?, '募集中')",
                "返還案件2" + suffix, customerId);
        long projectId2 = jdbcTemplate.queryForObject(
                "SELECT id FROM t_project WHERE project_name = ?", Long.class, "返還案件2" + suffix);
        jdbcTemplate.update(
                "INSERT INTO t_contract (tenant_id, contract_no, engineer_id, project_id, customer_id, start_date,"
                        + " selling_price, cost_price, settlement_hours_min, settlement_hours_max, status,"
                        + " acceptance_required, acceptance_exemption_reason)"
                        + " VALUES ('default', ?, ?, ?, ?, '2026-01-01', 600000, 300000, 140, 180, '稼動中',"
                        + " 0, '検収不要特約')",
                "RET-C2" + suffix, engineerId2, projectId2, customerId);
        long contractId2 = jdbcTemplate.queryForObject(
                "SELECT id FROM t_contract WHERE contract_no = ?", Long.class, "RET-C2" + suffix);
        jdbcTemplate.update(
                "INSERT INTO t_work_record (contract_id, work_month, actual_hours, billing_amount,"
                        + " applied_selling_price, status)"
                        + " VALUES (?, '2026-07', 160.00, 600000, 600000, '確定')",
                contractId2);
        long workRecordId2 = jdbcTemplate.queryForObject(
                "SELECT id FROM t_work_record WHERE contract_id = ? AND work_month = '2026-07'",
                Long.class, contractId2);

        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);
        assertEquals(0, new BigDecimal("1162500").compareTo(original.getSubtotal()));
        assertEquals(0, new BigDecimal("1278750").compareTo(original.getTotal()));
        long baseItemId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_invoice_item WHERE invoice_id = ? AND work_record_id = ?"
                        + " AND line_type = 'BASE'",
                Long.class, original.getId(), workRecordId);
        long underItemId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_invoice_item WHERE invoice_id = ? AND work_record_id = ?"
                        + " AND line_type = 'UNDER'",
                Long.class, original.getId(), workRecordId);
        long baseItemId2 = jdbcTemplate.queryForObject(
                "SELECT id FROM t_invoice_item WHERE invoice_id = ? AND work_record_id = ?"
                        + " AND line_type = 'BASE'",
                Long.class, original.getId(), workRecordId2);

        // 控除行だけの返還を他契約の返還で相殺しても、実績1の実効請求額が
        // 原純額562,500を超えて増えるため拒否する。
        var deductionOnly = new com.ses.dto.invoice.InvoiceReturnRequest();
        var underLine = new com.ses.dto.invoice.InvoiceReturnRequest.Line();
        underLine.setOriginalItemId(underItemId);
        underLine.setAmount(new BigDecimal("-37500"));
        var otherLine = new com.ses.dto.invoice.InvoiceReturnRequest.Line();
        otherLine.setOriginalItemId(baseItemId2);
        otherLine.setAmount(new BigDecimal("100000"));
        deductionOnly.setLines(java.util.List.of(underLine, otherLine));
        BusinessException masked = assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(original.getId(), deductionOnly));
        assertEquals("error.invoice.returnTotalInvalid", masked.getMessage());

        // 基本行へ62,500返還した後の残りは、基本行の残額537,500ではなく
        // 控除後純額の残り500,000。500,001は累計562,501＞562,500で拒否する。
        Invoice first = invoiceService.createReturnInvoice(
                original.getId(), returnLines(baseItemId, 62500));
        assertEquals(0, new BigDecimal("-68750").compareTo(first.getTotal()));
        BusinessException exceeds = assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(
                        original.getId(), returnLines(baseItemId, 500001)));
        assertEquals(409, exceeds.getCode());
        // 明細金額（基本600,000）自体は超えず、控除後純額を超えた場面のため
        // 明細超過ではなく控除行も一緒に返還するよう伝える専用文言（#1700）。
        assertEquals("error.invoice.returnExceedsNetOfDeductions", exceeds.getMessage());

        // 残りちょうど500,000は通る。残額全額（基本37,500＋控除-37,500＋
        // 他契約600,000）で全額返還になり、返還合計は原請求額と一致する。
        Invoice second = invoiceService.createReturnInvoice(
                original.getId(), returnLines(baseItemId, 500000));
        assertEquals(0, new BigDecimal("-550000").compareTo(second.getTotal()));
        Invoice rest = invoiceService.createReturnInvoice(original.getId(), null);
        assertEquals(0, new BigDecimal("-660000").compareTo(rest.getTotal()));
        assertEquals("返還済", statusOf(original.getId()));
        assertEquals(0, original.getTotal().negate().compareTo(
                first.getTotal().add(second.getTotal()).add(rest.getTotal())));
    }

    @Test
    @DisplayName("未送付の部分返還を取り消すと原請求書は送付済へ戻る")
    void voidPartialReturnRestoresOriginal() {
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);
        Invoice partial = invoiceService.createReturnInvoice(
                original.getId(), returnLines(itemIdOf(original.getId(), "BASE"), 100000));
        assertEquals("一部返還", statusOf(original.getId()));

        invoiceService.voidInvoice(partial.getId());
        assertEquals("送付済", statusOf(original.getId()));
        assertEquals(workRecordId, claimOf(original.getId()));
        // 取消後は同じ金額を返還し直せる。
        invoiceService.createReturnInvoice(
                original.getId(), returnLines(itemIdOf(original.getId(), "BASE"), 100000));
        assertEquals("一部返還", statusOf(original.getId()));
    }

    @Test
    @DisplayName("返還作成・取消でpaid_dateがstatusと同期する")
    void returnChangeSyncsPaidDateWithStatus() {
        // PR #961 低1: 部分返還で入金額が実効請求額に届くと入金済＋最終入金日、
        // 返還取消で未完済へ戻ると paid_date は消える。
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);
        java.time.LocalDate paidDate = java.time.LocalDate.of(2026, 7, 15);
        var pay = new com.ses.dto.invoice.InvoicePaymentCreateRequest();
        pay.setPaidDate(paidDate);
        pay.setAmount(original.getTotal().subtract(new BigDecimal("110000")));
        invoiceService.addPayment(original.getId(), pay);
        assertEquals("一部入金", statusOf(original.getId()));
        assertNull(paidDateOf(original.getId()));

        Invoice partial = invoiceService.createReturnInvoice(
                original.getId(), returnLines(itemIdOf(original.getId(), "BASE"), 100000));
        assertEquals("入金済", statusOf(original.getId()));
        assertEquals(paidDate, paidDateOf(original.getId()));

        invoiceService.voidInvoice(partial.getId());
        assertEquals("一部入金", statusOf(original.getId()));
        assertNull(paidDateOf(original.getId()));

        // 全額入金後に全額返還すると返還済になり paid_date は残らない。
        var rest = new com.ses.dto.invoice.InvoicePaymentCreateRequest();
        rest.setPaidDate(java.time.LocalDate.of(2026, 7, 20));
        rest.setAmount(new BigDecimal("110000"));
        invoiceService.addPayment(original.getId(), rest);
        assertEquals("入金済", statusOf(original.getId()));
        assertEquals(java.time.LocalDate.of(2026, 7, 20), paidDateOf(original.getId()));

        invoiceService.createReturnInvoice(original.getId(), null);
        assertEquals("返還済", statusOf(original.getId()));
        assertNull(paidDateOf(original.getId()));
    }

    @Test
    @DisplayName("部分返還を分けても税率区分の累計税額は原請求書と一致する（残差吸収）")
    void partialReturnTaxResidual() {
        // 8%区分 1,007+1,007=2,014、税161（端数処理1回）の原請求書を直接作る。
        jdbcTemplate.update(
                "INSERT INTO t_invoice (invoice_no, customer_id, billing_month, subtotal, tax, total,"
                        + " status, invoice_type, tax_rate, tax_rounding_mode,"
                        + " taxable_8, tax_8, deleted_flag)"
                        + " VALUES (?, ?, '2026-07', 2014, 161, 2175, '送付済', 'NORMAL',"
                        + " 0.10, 'DOWN', 2014, 161, 0)",
                "RET-TAX-" + System.nanoTime(), customerId);
        long originalId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_invoice WHERE customer_id = ?", Long.class, customerId);
        for (int lineNo = 1; lineNo <= 2; lineNo++) {
            jdbcTemplate.update(
                    "INSERT INTO t_invoice_item (invoice_id, line_type, line_no, item_name,"
                            + " quantity, unit, unit_price, tax_category, amount)"
                            + " VALUES (?, 'ADJUST', ?, '軽減対象', 1, '式', 1007, '8R', 1007)",
                    originalId, lineNo);
        }
        java.util.List<Long> itemIds = jdbcTemplate.queryForList(
                "SELECT id FROM t_invoice_item WHERE invoice_id = ? ORDER BY line_no",
                Long.class, originalId);

        Invoice first = invoiceService.createReturnInvoice(
                originalId, returnLines(itemIds.get(0), 1007));
        // 1枚目: 1,007×8%=80.56→80（税率ごとに1回）。
        assertEquals(0, new BigDecimal("-80").compareTo(first.getTax8()));
        assertEquals("一部返還", statusOf(originalId));

        Invoice second = invoiceService.createReturnInvoice(
                originalId, returnLines(itemIds.get(1), 1007));
        // 2枚目: 残差 161-80=81 を吸収し、累計税額が原請求書と一致する。
        assertEquals(0, new BigDecimal("-81").compareTo(second.getTax8()));
        assertEquals("返還済", statusOf(originalId));
        assertEquals(0, new BigDecimal("-2175")
                .compareTo(first.getTotal().add(second.getTotal())));
    }

    @Test
    @DisplayName("純粋取消は締め未請求チェックと請求生成から実績を外す")
    void pureCancellationExcludedFromClosingAndGenerate() {
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);

        // 部分返還への純粋取消指定は拒否する。
        var partialExcluded = returnLines(itemIdOf(original.getId(), "BASE"), 100000);
        partialExcluded.setRebillExcluded(true);
        BusinessException rejected = assertThrows(BusinessException.class,
                () -> invoiceService.createReturnInvoice(original.getId(), partialExcluded));
        assertEquals(400, rejected.getCode());

        var request = new com.ses.dto.invoice.InvoiceReturnRequest();
        request.setRebillExcluded(true);
        invoiceService.createReturnInvoice(original.getId(), request);
        assertEquals("返還済", statusOf(original.getId()));

        // 未請求抽出（締めチェック・請求生成の共通定義）に出ない。
        assertTrue(invoiceMapper.selectUnbilledWorkRecords(customerId, "2026-07").isEmpty());
        assertTrue(invoiceMapper.selectUnbilledWorkRecordsAll("2026-07", "default").stream()
                .noneMatch(dto -> workRecordId == dto.getWorkRecordId()));
        assertThrows(BusinessException.class,
                () -> invoiceService.generate(customerId, "2026-07"));
    }

    @Test
    @DisplayName("締め済み月の返還起因再請求は翌開月へ振り替えて請求する")
    void rebillAfterClosingCarriesToNextOpenMonth() {
        Invoice original = invoiceService.generate(customerId, "2026-07");
        invoiceService.changeStatus(original.getId(), "送付済", null);
        invoiceService.createReturnInvoice(original.getId(), null);
        assertEquals("返還済", statusOf(original.getId()));

        // 対象月を締める（返還で未請求へ戻った実績が残ったまま締め済みになった状態）。
        // 締め行は請求生成時のロックで確保済みのため、確定日時だけ刻む。
        jdbcTemplate.update(
                "UPDATE t_monthly_closing SET confirmed_at = CURRENT_TIMESTAMP"
                        + " WHERE tenant_id = 'default' AND work_month = '2026-07'");

        Invoice rebilled = invoiceService.generate(customerId, "2026-07");
        // 請求月は翌開月へ振り替わり、件名は元の対象月を示す。
        assertEquals("2026-08", rebilled.getBillingMonth());
        assertTrue(rebilled.getSubject().contains("2026年7月分"));
        assertEquals(workRecordId, claimOf(rebilled.getId()));

        // 返還起因の未請求が残っていなければ、締め済み月への請求は従来どおり拒否する。
        BusinessException locked = assertThrows(BusinessException.class,
                () -> invoiceService.generate(customerId, "2026-07"));
        assertEquals(400, locked.getCode());
    }
}
