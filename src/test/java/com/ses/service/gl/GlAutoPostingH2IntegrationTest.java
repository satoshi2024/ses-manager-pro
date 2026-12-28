package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlAutoPostingDtos.BackfillResult;
import com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest;
import com.ses.dto.gl.GlAutoPostingDtos.ExpenseAccountingConfirmRequest;
import com.ses.dto.gl.GlBookDtos.ReconciliationDiagnostics;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlClosingDtos.MonthStatusView;
import com.ses.dto.gl.GlClosingDtos.PendingItemView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.entity.ExpenseAccountingJob;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.MonthlyClosing;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlPostingRequest;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.service.expense.ExpenseAccountingSender;
import com.ses.service.expense.impl.LedgerExpenseAccountingSender;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** #1570 / #1571 / #1572 自動仕訳の H2 結合テスト。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
class GlAutoPostingH2IntegrationTest {

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlAutoPostingService autoPostingService;
    @Autowired private GlBookService bookService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlPeriodClosingService closingService;
    @Autowired private GlEntryMapper entryMapper;
    @Autowired private LedgerExpenseAccountingSender ledgerSender;
    @Autowired private ExpenseRequestMapper expenseRequestMapper;
    @Autowired private MonthlyClosingMapper monthlyClosingMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final Long ENTITY_ID = 9301L;

    @BeforeEach
    void setUp() {
        loginAdmin();
        cleanFixture();

        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (?, 'GL-S2', 'ステージ2テスト法人', '事業部', '2020-01-01', '有効', 0)", ENTITY_ID);

        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(ENTITY_ID);
        s.setEffectiveFrom(LocalDate.of(2026, 1, 1));
        s.setBookkeepingStartDate(LocalDate.of(2026, 1, 1));
        s.setAutoPostingStartDate(LocalDate.of(2026, 1, 1));
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod("EXCLUSIVE");
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setNormalBusinessCycleMonths(2);
        s.setSmallAmountExceptionEnabled(1);
        foundationService.saveSetting(s);

        PeriodSaveRequest p = new PeriodSaveRequest();
        p.setLegalEntityId(ENTITY_ID);
        p.setPeriodNumber(1);
        p.setName("第1期");
        p.setStartDate(LocalDate.of(2026, 1, 1));
        p.setEndDate(LocalDate.of(2026, 12, 31));
        foundationService.createPeriod(p);
        foundationService.initializeDefaultAccounts(ENTITY_ID);

        jdbcTemplate.update("INSERT INTO m_customer (id, tenant_id, legal_entity_id, company_name, deleted_flag) "
                + "VALUES (9301, 'default', ?, '架空顧客株式会社', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_engineer (id, tenant_id, legal_entity_id, full_name, employment_type, deleted_flag) "
                + "VALUES (9301, 'default', ?, '架空 太郎', '正社員', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_project (id, legal_entity_id, customer_id, project_name, deleted_flag) "
                + "VALUES (9301, ?, 9301, '架空プロジェクト', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_contract (id, tenant_id, legal_entity_id, customer_id, engineer_id, project_id, start_date, end_date, selling_price, cost_price, contract_type, deleted_flag) "
                + "VALUES (9301, 'default', ?, 9301, 9301, 9301, '2026-04-01', '2027-03-31', 800000, 500000, '準委任', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_work_record (id, contract_id, work_month, actual_hours, billing_amount, payment_amount, status) "
                + "VALUES (9301, 9301, '2026-10', 160, 800000, 500000, '確定')");
    }

    @AfterEach
    void clear() {
        try {
            cleanFixture();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private void cleanFixture() {
        jdbcTemplate.update("DELETE FROM t_gl_line");
        jdbcTemplate.update("DELETE FROM t_gl_entry");
        jdbcTemplate.update("DELETE FROM t_gl_auto_journal_pending");
        jdbcTemplate.update("DELETE FROM t_gl_posting_request");
        jdbcTemplate.update("DELETE FROM t_invoice_payment");
        jdbcTemplate.update("DELETE FROM t_invoice_item");
        jdbcTemplate.update("DELETE FROM t_invoice");
        jdbcTemplate.update("DELETE FROM t_bp_payment");
        jdbcTemplate.update("DELETE FROM t_work_record");
        jdbcTemplate.update("DELETE FROM t_contract");
        jdbcTemplate.update("DELETE FROM t_expense_request");
        jdbcTemplate.update("DELETE FROM m_bp_company WHERE id >= 9300");
        jdbcTemplate.update("DELETE FROM t_engineer WHERE id >= 9300");
        jdbcTemplate.update("DELETE FROM t_project WHERE id >= 9300");
        jdbcTemplate.update("DELETE FROM m_customer WHERE id >= 9300");
        jdbcTemplate.update("DELETE FROM m_gl_master_history WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM m_gl_account WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period_event WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period_sequence WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period_month WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM m_gl_setting WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month IN ('2026-06', '2026-10')");
        jdbcTemplate.update("DELETE FROM t_issuer_bank_account WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM m_organization_unit WHERE legal_entity_id = ?", ENTITY_ID);
    }

    @Test
    void ac06_請求書混合税率と振込手数料と非破壊取消と再実行と一括作成冪等性が機能する() {
        // 10% + 8%軽減 + 非課税の混合請求書（7/5発行だが役務提供は6/30）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, taxable_10, tax_10, taxable_8, tax_8, exempt_amount, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9301, ?, 9301, 'INV-S2-001', '2026-06', '送付済', 115000, 10800, 125800, "
                + "100000, 10000, 10000, 800, 5000, '2026-07-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) "
                + "VALUES (9301, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-06-01', '2026-06-30')");

        // 7/10 入金（振込手数料 440円 → 支払手数料 400 + 仮受消費税等 40）
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9301, 9301, 125360, 440, '2026-07-10', 0)");

        BackfillResult first = autoPostingService.backfill(ENTITY_ID, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 31));
        assertThat(first.getPosted()).isEqualTo(2);
        assertThat(first.getStopped()).isZero();

        // 2回目実行は重複ゼロ
        BackfillResult second = autoPostingService.backfill(ENTITY_ID, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 31));
        assertThat(second.getEnqueued()).isZero();
        assertThat(second.getPosted()).isZero();

        // 売上仕訳の計上日は 2026-06-30（発行日 7/5 ではない）
        List<Long> invIds = entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9301L, List.of(GlAutoPostingService.EVT_INVOICE_SENT));
        assertThat(invIds).hasSize(1);
        EntryView invEntry = entryService.getEntry(invIds.get(0));
        assertThat(invEntry.getTransactionDate()).isEqualTo(LocalDate.of(2026, 6, 30));
        assertThat(invEntry.getTotalDebit()).isEqualByComparingTo("125800");

        // 入金仕訳で手数料が 400（支払手数料）と 40（仮受消費税等 SALE_RETURN_10）に分かれる
        List<Long> payIds = entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE_PAYMENT, 9301L, List.of("PAYMENT:9301"));
        assertThat(payIds).hasSize(1);
        EntryView payEntry = entryService.getEntry(payIds.get(0));
        assertThat(payEntry.getLines()).anySatisfy(l -> {
            if ("6180".equals(l.getAccountCode())) {
                assertThat(l.getAmount()).isEqualByComparingTo("400");
                assertThat(l.getTaxCode()).isEqualTo("SALE_RETURN_10");
            }
        });

        // 6月末時点でも照合が完全一致する（高1: 7/5発行の6月分請求書）
        ReconciliationDiagnostics juneDiag = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 6, 30));
        assertThat(juneDiag.isBusinessArMatch()).isTrue();
        assertThat(juneDiag.getBusinessArTotal()).isEqualByComparingTo("125800");
        assertThat(juneDiag.getGlArBalance()).isEqualByComparingTo("125800");

        // 業務の月次締め済みなら6月末の会計締めも通る（高1）
        MonthlyClosing bizJune = new MonthlyClosing();
        bizJune.setTenantId("default");
        bizJune.setWorkMonth("2026-06");
        bizJune.setConfirmedBy(9000L);
        bizJune.setConfirmedAt(LocalDateTime.of(2026, 7, 6, 9, 0));
        bizJune.setVersion(0);
        monthlyClosingMapper.insert(bizJune);
        MonthStatusView juneStatus = closingService.getMonthStatus(ENTITY_ID, "2026-06");
        assertThat(juneStatus.isReadyToClose()).isTrue();
        MonthCloseRequest cr = new MonthCloseRequest();
        cr.setLegalEntityId(ENTITY_ID);
        cr.setWorkMonth("2026-06");
        assertThat(closingService.closeMonth(cr).getStatus()).isEqualTo("CLOSED");

        // 売掛金残高の照合が完全一致（全額消込済 → 業務0 = 会計0）
        ReconciliationDiagnostics diag = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(diag.isBusinessArMatch()).isTrue();
    }

    @Test
    void 高2_返還後の入金振替と照合と取消と一部振替の一括作成重複防止が機能する() {
        // 原請求書 A（6/30計上, 110,000円）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9310, ?, 9301, 'INV-A', '2026-06', '返還済', 100000, 10000, 110000, '2026-07-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) "
                + "VALUES (9310, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-06-01', '2026-06-30')");
        // 返還請求書 R（7/15, -110,000円）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, original_invoice_id, deleted_flag) "
                + "VALUES (9311, ?, 9301, 'RET-A', '2026-06', '送付済', -100000, -10000, -110000, '2026-07-15', 'RETURN', 9310, 0)", ENTITY_ID);
        // 再請求書 B（110,000円、振替後の支払 p=9310 を持つ）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9312, ?, 9301, 'INV-B', '2026-06', '入金済', 100000, 10000, 110000, '2026-07-20', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) "
                + "VALUES (9312, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-06-01', '2026-06-30')");
        // 入金 p=9310 は最初 A 宛てに計上された後、invoice_id が B へ振替済み
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9310, 9310, 110000, 0, '2026-07-10', 0)");
        // 一部振替の残額行（transfer_source_payment_id = 9310）は backfill で二重作成されない
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9311, 9310, 5000, 0, '2026-07-10', 0, 9310)");

        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9310L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 6, 30), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_RETURN, 9311L, GlAutoPostingService.EVT_INVOICE_RETURN_SENT,
                LocalDate.of(2026, 7, 15), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9310L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 7, 10), null, 9000L)).getStatus()).isEqualTo("POSTED");

        // 振替後の DB 状態へ更新し、残額行は削除して全額振替の照合・取消を確認
        jdbcTemplate.update("DELETE FROM t_invoice_payment WHERE id = 9311");
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9312 WHERE id = 9310");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9312L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 7, 15), null, 9000L)).getStatus()).isEqualTo("POSTED");
        String xferPayload = "{\"paymentId\":9310,\"oldInvoiceId\":9310,\"newInvoiceId\":9312,\"amount\":\"110000\",\"transferDate\":\"2026-07-10\"}";
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, 9312L, "XFER:9310:9310",
                LocalDate.of(2026, 7, 10), xferPayload, 9000L)).getStatus()).isEqualTo("POSTED");

        ReconciliationDiagnostics afterXfer = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(afterXfer.isBusinessArMatch()).isTrue();
        assertThat(afterXfer.getArMismatches()).isEmpty();

        // 振替後の入金取消は source_id に依らず元入金仕訳と振替仕訳の両方を逆仕訳する
        jdbcTemplate.update("UPDATE t_invoice_payment SET cancelled_flag = 1 WHERE id = 9310");
        jdbcTemplate.update("UPDATE t_invoice SET status = '送付済' WHERE id = 9312");
        GlPostingRequest cancelReq = autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9310L, GlAutoPostingService.EVT_INVOICE_PAYMENT_CANCELLED,
                LocalDate.of(2026, 7, 10), null, 9000L));
        assertThat(cancelReq.getStatus()).isEqualTo("POSTED");
        ReconciliationDiagnostics afterCancel = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(afterCancel.isBusinessArMatch()).isTrue();
        assertThat(afterCancel.getBusinessArTotal()).isEqualByComparingTo("110000");

        // 一部振替残額行を挿入して backfill しても二重作成されない
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9312, 9310, 5000, 0, '2026-07-10', 0, 9310)");
        BackfillResult bf = autoPostingService.backfill(ENTITY_ID, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 31));
        assertThat(bf.getPosted()).isZero();
    }

    @Test
    void 高3_送付停止後の未送付戻しと再送付と旧依頼再実行で売上が二重にならない() {
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 0 WHERE legal_entity_id = ? AND code = '1130'", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9320, ?, 9301, 'INV-H3', '2026-10', '送付済', 100000, 10000, 110000, '2026-11-05', 'NORMAL', 0)", ENTITY_ID);

        Long req1 = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9320L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 10, 31), null, 9000L);
        assertThat(autoPostingService.dispatchRequest(req1).getStatus()).isEqualTo("STOPPED");

        // 未送付に戻す → 古い停止依頼・pending行が無効化される
        jdbcTemplate.update("UPDATE t_invoice SET status = '未送付' WHERE id = 9320");
        autoPostingService.dispatchRequest(autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9320L, GlAutoPostingService.EVT_INVOICE_UNSENT,
                LocalDate.of(2026, 10, 31), null, 9000L));
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM t_gl_posting_request WHERE id = ?", String.class, req1))
                .isEqualTo("SKIPPED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM t_gl_auto_journal_pending WHERE posting_request_id = ?", String.class, req1))
                .isEqualTo("RESOLVED");

        // 科目復旧後に再送付
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 1 WHERE legal_entity_id = ? AND code = '1130'", ENTITY_ID);
        jdbcTemplate.update("UPDATE t_invoice SET status = '送付済' WHERE id = 9320");
        Long req2 = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9320L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 10, 31), null, 9000L);
        assertThat(autoPostingService.dispatchRequest(req2).getStatus()).isEqualTo("POSTED");

        // 古い req1 は既に無効化（UNSENT_CANCELLED）されており、もう一度押しても二重計上されない
        GlPostingRequest retried = autoPostingService.dispatchRequest(req1);
        assertThat(retried.getStatus()).isEqualTo("SKIPPED");
        assertThat(retried.getReasonCode()).isEqualTo("UNSENT_CANCELLED");

        // 仮に別の STOPPED 依頼が直接残っていても ALREADY_POSTED で防がれる
        Long req3 = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9320L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 10, 31), null, 9000L);
        jdbcTemplate.update("UPDATE t_gl_posting_request SET status = 'STOPPED' WHERE id = ?", req3);
        GlPostingRequest retriedStopped = autoPostingService.dispatchRequest(req3);
        assertThat(retriedStopped.getStatus()).isEqualTo("SKIPPED");
        assertThat(retriedStopped.getReasonCode()).isEqualTo("ALREADY_POSTED");
        assertThat(entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9320L, List.of(GlAutoPostingService.EVT_INVOICE_SENT))).hasSize(1);
    }

    @Test
    void 中1中2_滞留PROCESSING復旧と法人未確定の停止記録が機能する() {
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9330, ?, 9301, 'INV-STALE', '2026-10', '送付済', 100000, 10000, 110000, '2026-11-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_gl_posting_request (tenant_id, legal_entity_id, source_type, source_id, source_event, event_seq, "
                + "work_month, transaction_date, status, attempt_count, created_at, updated_at) "
                + "VALUES ('default', ?, 'INVOICE', 9330, 'INVOICE_SENT', 1, '2026-10', '2026-10-31', 'PROCESSING', 1, ?, ?)",
                ENTITY_ID, LocalDateTime.now().minusMinutes(30), LocalDateTime.now().minusMinutes(30));

        int processed = autoPostingService.processPendingForTenant("default", 10);
        assertThat(processed).isEqualTo(1);
        assertThat(entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9330L, List.of(GlAutoPostingService.EVT_INVOICE_SENT))).hasSize(1);

        // 法人未確定（legal_entity_id NULL）でも止まった一覧に記録される
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9331, NULL, 9301, 'INV-NOENTITY', '2026-10', '送付済', 50000, 5000, 55000, '2026-10-31', 'NORMAL', 0)");
        autoPostingService.enqueue("default", null, GlAutoPostingService.SRC_INVOICE, 9331L,
                GlAutoPostingService.EVT_INVOICE_SENT, LocalDate.of(2026, 10, 31), null, 9000L);
        List<PendingItemView> pending = closingService.listPendingItems(ENTITY_ID, "2026-10");
        assertThat(pending).anySatisfy(p -> {
            assertThat(p.getSourceId()).isEqualTo(9331L);
            assertThat(p.getLegalEntityId()).isNull();
            assertThat(p.getReasonCode()).isEqualTo("LEGAL_ENTITY_MISSING");
        });
    }

    @Test
    void 中3中4中5中7_BPと経費の会計更新は支払済を拒否し未払時は原子的に差し替える() {
        jdbcTemplate.update("INSERT INTO t_issuer_bank_account (id, legal_entity_id, bank_name, branch_name, account_type, account_number, account_holder_kana, default_flag, sort_order) "
                + "VALUES (9301, ?, '架空銀行', '本店', '普通', '1234567', 'カ）カクウ', 1, 1)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO m_bp_company (id, tenant_id, legal_name, entity_type, status, deleted_flag) "
                + "VALUES (9302, 1, '架空BP2株式会社', 'CORPORATE', 'ACTIVE', 0)");
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, payee_company_name, "
                + "layer_order, amount, status, tax_confirmed_flag, company_bears_payment_flag, paid_bank_account_id, deleted_flag) "
                + "VALUES (9302, 9301, 9302, '架空BP2株式会社', '架空BP2株式会社', 1, 500000, '未払', 0, 1, 9301, 0)");

        // 口座IDを省略しても既存値を維持（低4）し、原子的差替依頼が作られる
        BpPaymentTaxUpdateRequest req = new BpPaymentTaxUpdateRequest();
        req.setServiceEndDate(LocalDate.of(2026, 10, 31));
        req.setTaxAmount(new BigDecimal("50000"));
        req.setCompanyBearsPayment(true);
        var updated = autoPostingService.updateBpPaymentTax(9302L, req);
        assertThat(updated.getPaidBankAccountId()).isEqualTo(9301L);

        // 支払済は409で拒否（中4）
        jdbcTemplate.update("UPDATE t_bp_payment SET status = '支払済' WHERE id = 9302");
        assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(9302L, req))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("alreadyPaid");

        // 他tenant/存在しないBPは404（中5）
        assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(999999L, req))
                .isInstanceOf(BusinessException.class);

        // 経費: 承認済仕訳後の会計更新は原子的差替、支払済は409（中7）
        jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, amount, "
                + "description, counterparty_name, has_invoice_reg, ledger_only_reason, status, version, deleted_flag) "
                + "VALUES (9302, 9301, 'EX-9302', '2026-10-20', '交通費', 11000, '移動費', 'テスト交通', 1, 'NONE', '承認済', 1, 0)");
        autoPostingService.dispatchRequest(autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_EXPENSE_REQUEST, 9302L, GlAutoPostingService.EVT_EXPENSE_APPROVED,
                LocalDate.of(2026, 10, 20), null, 9000L));
        ExpenseAccountingConfirmRequest ec = new ExpenseAccountingConfirmRequest();
        ec.setExpenseAccountCode("6150");
        ec.setTaxCode("PUR_10_INV");
        ec.setTaxAmount(new BigDecimal("1000"));
        ec.setLedgerOnlyReason("NONE");
        autoPostingService.confirmExpenseAccounting(9302L, ec);
        // 差替依頼を実行して1件の有効仕訳だけ残る
        autoPostingService.processPendingForTenant("default", 20);
        assertThat(entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_EXPENSE_REQUEST, 9302L, List.of(GlAutoPostingService.EVT_EXPENSE_APPROVED))).hasSize(1);

        jdbcTemplate.update("UPDATE t_expense_request SET status = '支払済' WHERE id = 9302");
        assertThatThrownBy(() -> autoPostingService.confirmExpenseAccounting(9302L, ec))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("alreadyPaid");
    }

    @Test
    void 中6_ledger送信は開始日前を成功対象外とし停止中はPENDINGを返す() {
        jdbcTemplate.update("UPDATE m_gl_setting SET auto_posting_start_date = '2026-10-01' WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, amount, "
                + "description, status, version, deleted_flag) "
                + "VALUES (9303, 9301, 'EX-OLD', '2026-09-15', '交通費', 5000, '開始日前', '承認済', 1, 0)");
        ExpenseRequest oldEx = expenseRequestMapper.selectByIdForTenant(9303L, "default");
        ExpenseAccountingJob oldJob = ExpenseAccountingJob.builder().tenantId("default").expenseRequestId(9303L).build();
        ExpenseAccountingSender.SendResult outRes = ledgerSender.send(oldEx, oldJob);
        assertThat(outRes.success()).isTrue();
        assertThat(outRes.correlationId()).isEqualTo("GL-OUT-OF-SCOPE");

        // 科目不足で STOPPED になった場合は試行回数を消費しない PENDING を返す
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 0 WHERE legal_entity_id = ? AND code = '6150'", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, amount, "
                + "description, status, version, deleted_flag) "
                + "VALUES (9304, 9301, 'EX-STOP', '2026-10-20', '交通費', 15000, '停止テスト', '承認済', 1, 0)");
        ExpenseRequest stopEx = expenseRequestMapper.selectByIdForTenant(9304L, "default");
        ExpenseAccountingJob stopJob = ExpenseAccountingJob.builder().tenantId("default").expenseRequestId(9304L).build();
        ExpenseAccountingSender.SendResult stopRes = ledgerSender.send(stopEx, stopJob);
        assertThat(stopRes.success()).isFalse();
        assertThat(stopRes.errorCode()).isEqualTo(ExpenseAccountingSender.PENDING);
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 1 WHERE legal_entity_id = ? AND code = '6150'", ENTITY_ID);
    }

    @Test
    void ac06_科目不足時は業務を止めず止まった一覧へ入れ修正後もう一度作るで作成できる() {
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 0 WHERE legal_entity_id = ? AND code = '1130'", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9302, ?, 9301, 'INV-S2-002', '2026-10', '送付済', 100000, 10000, 110000, '2026-11-05', 'NORMAL', 0)", ENTITY_ID);

        Long reqId = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9302L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 10, 31), null, 9000L);
        GlPostingRequest stopped = autoPostingService.dispatchRequest(reqId);
        assertThat(stopped.getStatus()).isEqualTo("STOPPED");

        Integer pendingCnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE posting_request_id = ? AND status = 'PENDING'",
                Integer.class, reqId);
        assertThat(pendingCnt).isEqualTo(1);

        // 科目を復旧して「もう一度作る」を実行
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 1 WHERE legal_entity_id = ? AND code = '1130'", ENTITY_ID);
        autoPostingService.retryRequest(reqId);

        Integer resolvedCnt = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM t_gl_auto_journal_pending WHERE posting_request_id = ? AND status = 'RESOLVED'",
                Integer.class, reqId);
        assertThat(resolvedCnt).isEqualTo(1);
    }

    @Test
    void ac07_bp70パーセント経過措置と未確認停止と支払手数料仕訳が正しく作成される() {
        jdbcTemplate.update("INSERT INTO m_bp_company (id, tenant_id, legal_name, entity_type, status, deleted_flag) "
                + "VALUES (9301, 1, '架空BP株式会社', 'CORPORATE', 'ACTIVE', 0)");
        // 既存互換: tax_confirmed_flag=0 の行は止まった一覧へ
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, payee_company_name, "
                + "layer_order, amount, status, tax_confirmed_flag, company_bears_payment_flag, deleted_flag) "
                + "VALUES (9301, 9301, 9301, '架空BP株式会社', '架空BP株式会社', 1, 500000, '未払', 0, 1, 0)");

        Long stopReq = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_BP_PAYMENT, 9301L, GlAutoPostingService.EVT_BP_ACCRUED,
                LocalDate.of(2026, 10, 31), null, 9000L);
        assertThat(autoPostingService.dispatchRequest(stopReq).getStatus()).isEqualTo("STOPPED");

        // 税確定（2026-10-31 → 70%経過措置）
        jdbcTemplate.update("UPDATE t_bp_payment SET tax_rate = 0.1000, tax_amount = 50000, tax_inclusive_amount = 550000, "
                + "tax_confirmed_flag = 1, service_end_date = '2026-10-31', invoice_registered_flag = 0, "
                + "deductible_ratio = 0.7000, transitional_measure_flag = 1, status = '支払済', paid_date = '2026-11-30', "
                + "bank_transfer_fee = 145 WHERE id = 9301");

        GlPostingRequest accrued = autoPostingService.dispatchRequest(stopReq);
        assertThat(accrued.getStatus()).isEqualTo("POSTED");
        EntryView accEntry = entryService.getEntry(accrued.getEntryId());
        assertThat(accEntry.getLines()).filteredOn(l -> "5110".equals(l.getAccountCode()))
                .singleElement().satisfies(l -> assertThat(l.getAmount()).isEqualByComparingTo("515000"));
        assertThat(accEntry.getLines()).filteredOn(l -> "1170".equals(l.getAccountCode()))
                .singleElement().satisfies(l -> assertThat(l.getAmount()).isEqualByComparingTo("35000"));

        // 支払仕訳（振込手数料145円 → 132円 + 仮払消費税13円）。2回目依頼でも二重計上されない
        Long payReq1 = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_BP_PAYMENT, 9301L, GlAutoPostingService.EVT_BP_PAID,
                LocalDate.of(2026, 11, 30), null, 9000L);
        Long payReq2 = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_BP_PAYMENT, 9301L, GlAutoPostingService.EVT_BP_PAID,
                LocalDate.of(2026, 11, 30), null, 9000L);
        GlPostingRequest pr1 = autoPostingService.dispatchRequest(payReq1);
        GlPostingRequest pr2 = autoPostingService.dispatchRequest(payReq2);
        assertThat(pr1.getStatus()).isEqualTo("POSTED");
        assertThat(pr2.getStatus()).isEqualTo("SKIPPED");

        EntryView paidEntry = entryService.getEntry(pr1.getEntryId());
        assertThat(paidEntry.getLines()).filteredOn(l -> "6180".equals(l.getAccountCode()))
                .singleElement().satisfies(l -> assertThat(l.getAmount()).isEqualByComparingTo("132"));
        assertThat(paidEntry.getLines()).filteredOn(l -> "1170".equals(l.getAccountCode()))
                .singleElement().satisfies(l -> assertThat(l.getAmount()).isEqualByComparingTo("13"));
    }

    @Test
    void ac08_ledger送信でfreeeを使わずに承認経費が仕訳化される() {
        jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, amount, "
                + "description, counterparty_name, has_invoice_reg, ledger_only_reason, status, version, deleted_flag) "
                + "VALUES (9301, 9301, 'EX-9301', '2026-10-20', '交通費', 12000, '電車代', 'テスト鉄道', 0, 'PUBLIC_TRANSIT', '承認済', 1, 0)");

        ExpenseRequest ex = expenseRequestMapper.selectByIdForTenant(9301L, "default");
        ExpenseAccountingJob job = ExpenseAccountingJob.builder()
                .tenantId("default").expenseRequestId(9301L).build();
        ExpenseAccountingSender.SendResult res = ledgerSender.send(ex, job);
        assertThat(res.success()).isTrue();
        assertThat(res.correlationId()).startsWith("GL-");

        // 2回目でも二重作成されず同じ仕訳IDを返す
        ExpenseAccountingSender.SendResult res2 = ledgerSender.send(ex, job);
        assertThat(res2.success()).isTrue();
        assertThat(res2.correlationId()).isEqualTo(res.correlationId());

        Long entryId = Long.valueOf(res.correlationId().substring(3));
        EntryView entry = entryService.getEntry(entryId);
        assertThat(entry.getLines()).filteredOn(l -> "6150".equals(l.getAccountCode()))
                .singleElement().satisfies(l -> assertThat(l.getAmount()).isEqualByComparingTo("10910")); // 12000 - floor(12000*10/110=1090)
        assertThat(entry.getLines()).filteredOn(l -> "1170".equals(l.getAccountCode()))
                .singleElement().satisfies(l -> assertThat(l.getAmount()).isEqualByComparingTo("1090"));
    }

    private void loginAdmin() {
        SysUser user = new SysUser();
        user.setId(9000L);
        user.setUsername("gl-s2-admin");
        user.setRealName("管理者テスト");
        user.setPassword("dummy");
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId("default");
        LoginUser loginUser = new LoginUser(user,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_管理者")),
                "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities()));
    }
}
