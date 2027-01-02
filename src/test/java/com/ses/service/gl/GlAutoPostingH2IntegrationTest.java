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
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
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
@Sql(scripts = "/sql/permission-group-seed-cleanup-h2.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_CLASS)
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
        // #1682: active source claim を残すと、仕訳ID再利用時に sourceAlreadyPosted で止まる
        jdbcTemplate.update("DELETE FROM t_gl_active_source_entry");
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
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month IN ('2026-05', '2026-06', '2026-07', '2026-10')");
        jdbcTemplate.update("DELETE FROM t_issuer_bank_account WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM m_organization_unit WHERE legal_entity_id = ?", ENTITY_ID);
    }

    @Test
    void ac06_請求書混合税率と振込手数料と非破壊取消と再実行と一括作成冪等性が機能する() {
        // 10% + 8%軽減 + 対象外（不課税）の混合請求書（7/5発行だが役務提供は6/30）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, taxable_10, tax_10, taxable_8, tax_8, exempt_amount, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9301, ?, 9301, 'INV-S2-001', '2026-06', '送付済', 115000, 10800, 125800, "
                + "100000, 10000, 10000, 800, 5000, '2026-07-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) "
                + "VALUES (9301, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-06-01', '2026-06-30')");
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category) "
                + "VALUES (9301, 'EXPENSE', 2, '立替交通費', 1, 5000, 5000, 'EXEMPT')");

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
        // #1682: 明細「対象外」は非課税（NON_TAXABLE）ではなく不課税（OUT_OF_SCOPE）で計上する
        assertThat(invEntry.getLines()).anySatisfy(l -> {
            assertThat(l.getTaxCode()).isEqualTo("OUT_OF_SCOPE");
            assertThat(l.getAmount()).isEqualByComparingTo("5000");
        });
        assertThat(invEntry.getLines()).noneMatch(l -> "NON_TAXABLE".equals(l.getTaxCode()));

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
    void issue1682_対象外と非課税を分けて計上し返還も分け不一致は停止する() {
        // 請求書IDは自動採番と衝突しない大きな値を使う（active source claim がテスト間で残るため）。
        // 10% 100,000 + 対象外（EXEMPT）3,000 + 非課税（NONTAX）2,000 の請求書。
        // exempt_amount は合計5,000だが、仕訳は OUT_OF_SCOPE 3,000 と NON_TAXABLE 2,000 に分かれる。
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, taxable_10, tax_10, taxable_8, tax_8, exempt_amount, issued_date, invoice_type, deleted_flag) "
                + "VALUES (168201, ?, 9301, 'INV-1682', '2026-06', '送付済', 105000, 10000, 115000, "
                + "100000, 10000, 0, 0, 5000, '2026-07-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) "
                + "VALUES (168201, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-06-01', '2026-06-30')");
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category) "
                + "VALUES (168201, 'EXPENSE', 2, '立替交通費', 1, 3000, 3000, 'EXEMPT')");
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category) "
                + "VALUES (168201, 'ADJUST', 3, '非課税売上', 1, 2000, 2000, 'NONTAX')");

        GlPostingRequest posted = autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 168201L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 6, 30), null, 9000L));
        assertThat(posted.getStatus()).as("reason=%s %s", posted.getReasonCode(), posted.getReasonMessage())
                .isEqualTo("POSTED");
        List<Long> invIds = entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 168201L, List.of(GlAutoPostingService.EVT_INVOICE_SENT));
        EntryView invEntry = entryService.getEntry(invIds.get(0));
        assertThat(invEntry.getLines()).anySatisfy(l -> {
            assertThat(l.getTaxCode()).isEqualTo("OUT_OF_SCOPE");
            assertThat(l.getSide()).isEqualTo("CREDIT");
            assertThat(l.getAmount()).isEqualByComparingTo("3000");
        });
        assertThat(invEntry.getLines()).anySatisfy(l -> {
            assertThat(l.getTaxCode()).isEqualTo("NON_TAXABLE");
            assertThat(l.getSide()).isEqualTo("CREDIT");
            assertThat(l.getAmount()).isEqualByComparingTo("2000");
        });

        // 返還請求書（明細税区分は原明細から複製される想定）も同じく分かれる
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, taxable_10, tax_10, taxable_8, tax_8, exempt_amount, issued_date, invoice_type, original_invoice_id, deleted_flag) "
                + "VALUES (168202, ?, 9301, 'RET-1682', '2026-06', '送付済', -105000, -10000, -115000, "
                + "-100000, -10000, 0, 0, -5000, '2026-07-15', 'RETURN', 168201, 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category) "
                + "VALUES (168202, 'BASE', 1, 'SES支援', 1, -100000, -100000, '10')");
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category) "
                + "VALUES (168202, 'EXPENSE', 2, '立替交通費', 1, -3000, -3000, 'EXEMPT')");
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category) "
                + "VALUES (168202, 'ADJUST', 3, '非課税売上', 1, -2000, -2000, 'NONTAX')");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_RETURN, 168202L, GlAutoPostingService.EVT_INVOICE_RETURN_SENT,
                LocalDate.of(2026, 7, 15), null, 9000L)).getStatus()).isEqualTo("POSTED");
        List<Long> retIds = entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE_RETURN, 168201L, List.of("RETURN:168202"));
        EntryView retEntry = entryService.getEntry(retIds.get(0));
        assertThat(retEntry.getLines()).anySatisfy(l -> {
            assertThat(l.getTaxCode()).isEqualTo("OUT_OF_SCOPE");
            assertThat(l.getSide()).isEqualTo("DEBIT");
            assertThat(l.getAmount()).isEqualByComparingTo("3000");
        });
        assertThat(retEntry.getLines()).anySatisfy(l -> {
            assertThat(l.getTaxCode()).isEqualTo("NON_TAXABLE");
            assertThat(l.getSide()).isEqualTo("DEBIT");
            assertThat(l.getAmount()).isEqualByComparingTo("2000");
        });

        // exempt_amount と明細合計が一致しない請求書は内訳を推測せず停止する
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, taxable_10, tax_10, taxable_8, tax_8, exempt_amount, issued_date, invoice_type, deleted_flag) "
                + "VALUES (168203, ?, 9301, 'INV-1682-BAD', '2026-06', '送付済', 105000, 10000, 115000, "
                + "100000, 10000, 0, 0, 5000, '2026-07-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) "
                + "VALUES (168203, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-06-01', '2026-06-30')");
        GlPostingRequest stopped = autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 168203L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 6, 30), null, 9000L));
        assertThat(stopped.getStatus()).isEqualTo("STOPPED");
        assertThat(stopped.getReasonCode()).isEqualTo("INVOICE_TAX_CATEGORY_MISMATCH");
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

        // 再バックフィルで二重計上されないこと（9310/9311/9312はいずれも計上済みまたは取消済み）
        BackfillResult bf = autoPostingService.backfill(ENTITY_ID, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 31));
        assertThat(bf.getPosted()).isZero();
    }

    @Test
    void 回2高1_入金と返還の月が違う再請求と未送付再請求でも入金月と当月を照合し締められる() {
        // 5月分の請求書 A（5/31計上, 110,000円）を 6/25 に入金
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9340, ?, 9301, 'INV-M5', '2026-05', '返還済', 100000, 10000, 110000, '2026-06-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) "
                + "VALUES (9340, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-05-01', '2026-05-31')");
        // 7/15 全額返還 R（-110,000円）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, original_invoice_id, deleted_flag) "
                + "VALUES (9341, ?, 9301, 'RET-M5', '2026-05', '送付済', -100000, -10000, -110000, '2026-07-15', 'RETURN', 9340, 0)", ENTITY_ID);
        // 再請求書 B（最初は未送付、振替入金 6/25 を保持）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9342, ?, 9301, 'INV-M5-B', '2026-05', '未送付', 100000, 10000, 110000, '2026-07-15', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) "
                + "VALUES (9342, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-05-01', '2026-05-31')");
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9340, 9340, 110000, 0, '2026-06-25', 0)");

        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9340L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 5, 31), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9340L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 6, 25), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_RETURN, 9341L, GlAutoPostingService.EVT_INVOICE_RETURN_SENT,
                LocalDate.of(2026, 7, 15), null, 9000L)).getStatus()).isEqualTo("POSTED");

        // 入金を B（未送付）へ振り替えた直後
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9342 WHERE id = 9340");
        String xferPayload = "{\"paymentId\":9340,\"oldInvoiceId\":9340,\"newInvoiceId\":9342,\"amount\":\"110000\",\"transferDate\":\"2026-06-25\"}";
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, 9342L, "XFER:9340:9340",
                LocalDate.of(2026, 6, 25), xferPayload, 9000L)).getStatus()).isEqualTo("POSTED");

        // B が未送付のまま 6/30 照合 → A(+110,000) + B(-110,000) = 0 で完全一致
        ReconciliationDiagnostics juneUnsent = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 6, 30));
        assertThat(juneUnsent.isBusinessArMatch()).isTrue();
        assertThat(juneUnsent.getBusinessArTotal()).isEqualByComparingTo("0");
        assertThat(juneUnsent.getGlArBalance()).isEqualByComparingTo("0");

        // B が未送付のまま 7/31 照合 → A(0) + B(-110,000) = -110,000 で完全一致
        ReconciliationDiagnostics julyUnsent = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(julyUnsent.isBusinessArMatch()).isTrue();
        assertThat(julyUnsent.getBusinessArTotal()).isEqualByComparingTo("-110000");

        // B を送付済（入金済）にして計上（計上日 7/15）しても 6/30 と 7/31 の両方で完全一致し、6月を締められる
        jdbcTemplate.update("UPDATE t_invoice SET status = '入金済' WHERE id = 9342");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9342L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 7, 15), null, 9000L)).getStatus()).isEqualTo("POSTED");
        ReconciliationDiagnostics juneSent = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 6, 30));
        assertThat(juneSent.isBusinessArMatch()).isTrue();
        assertThat(juneSent.getBusinessArTotal()).isEqualByComparingTo("0");
        ReconciliationDiagnostics julySent = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(julySent.isBusinessArMatch()).isTrue();
        assertThat(julySent.getBusinessArTotal()).isEqualByComparingTo("0");

        MonthlyClosing bizMay = new MonthlyClosing();
        bizMay.setTenantId("default");
        bizMay.setWorkMonth("2026-06");
        bizMay.setConfirmedBy(9000L);
        bizMay.setConfirmedAt(LocalDateTime.of(2026, 7, 16, 9, 0));
        bizMay.setVersion(0);
        monthlyClosingMapper.insert(bizMay);
        MonthCloseRequest cr = new MonthCloseRequest();
        cr.setLegalEntityId(ENTITY_ID);
        cr.setWorkMonth("2026-06");
        assertThat(closingService.closeMonth(cr).getStatus()).isEqualTo("CLOSED");
    }

    @Test
    void 回2中1_一部振替でPとRの仕訳が分割されP取消R再振替R取消backfillがすべて一致する() {
        // 原請求 A（110,000円, 全額返還済）, 入金 P=110,000円（60,000円を B へ、残額 R=50,000円を A へ残す）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9350, ?, 9301, 'INV-P-A', '2026-06', '返還済', 100000, 10000, 110000, '2026-06-30', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, original_invoice_id, deleted_flag) "
                + "VALUES (9351, ?, 9301, 'RET-P-A', '2026-06', '送付済', -100000, -10000, -110000, '2026-07-05', 'RETURN', 9350, 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9352, ?, 9301, 'INV-P-B', '2026-06', '入金済', 54545, 5455, 60000, '2026-07-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9353, ?, 9301, 'INV-P-C', '2026-06', '未送付', 45455, 4545, 50000, '2026-07-10', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9350, 9350, 110000, 0, '2026-07-01', 0)");

        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9350L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 6, 30), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9350L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 7, 1), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_RETURN, 9351L, GlAutoPostingService.EVT_INVOICE_RETURN_SENT,
                LocalDate.of(2026, 7, 5), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9352L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 7, 5), null, 9000L)).getStatus()).isEqualTo("POSTED");

        // 一部振替後の DB 状態（P=60k→B, R=50k→A）と分割依頼
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9352, amount = 60000 WHERE id = 9350");
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9351, 9350, 50000, 0, '2026-07-01', 0, 9350)");
        String splitPayload = "{\"paymentId\":9350,\"oldInvoiceId\":9350,\"newInvoiceId\":9352,\"amount\":\"60000\","
                + "\"movedAmount\":\"60000\",\"movedFee\":\"0\",\"remAmount\":\"50000\",\"remFee\":\"0\","
                + "\"bankAccountId\":null,\"isPartial\":true,\"remainderPaymentId\":9351,\"transferDate\":\"2026-07-01\"}";
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, 9352L, "XFER:9350:9350",
                LocalDate.of(2026, 7, 1), splitPayload, 9000L)).getStatus()).isEqualTo("POSTED");

        // 分割後は A(-50,000), B(0) で一致し、backfill でも重複計上されない
        ReconciliationDiagnostics afterSplit = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(afterSplit.isBusinessArMatch()).isTrue();
        assertThat(afterSplit.getBusinessArTotal()).isEqualByComparingTo("-50000");
        assertThat(autoPostingService.backfill(ENTITY_ID, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 31)).getPosted()).isZero();

        // P だけを取り消す → B が 60,000 になり、A の R(50,000) は有効のまま残る
        jdbcTemplate.update("UPDATE t_invoice_payment SET cancelled_flag = 1 WHERE id = 9350");
        jdbcTemplate.update("UPDATE t_invoice SET status = '送付済' WHERE id = 9352");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9350L, GlAutoPostingService.EVT_INVOICE_PAYMENT_CANCELLED,
                LocalDate.of(2026, 7, 1), null, 9000L)).getStatus()).isEqualTo("POSTED");
        ReconciliationDiagnostics afterCancelP = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(afterCancelP.isBusinessArMatch()).isTrue();
        assertThat(afterCancelP.getBusinessArTotal()).isEqualByComparingTo("10000");

        // R(50,000) を C へ再振替 → A(0), C(0), B(60,000) で一致
        jdbcTemplate.update("UPDATE t_invoice SET status = '入金済' WHERE id = 9353");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9353L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 7, 10), null, 9000L)).getStatus()).isEqualTo("POSTED");
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9353 WHERE id = 9351");
        String xferR = "{\"paymentId\":9351,\"oldInvoiceId\":9350,\"newInvoiceId\":9353,\"amount\":\"50000\",\"transferDate\":\"2026-07-01\"}";
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, 9353L, "XFER:9351:9350",
                LocalDate.of(2026, 7, 1), xferR, 9000L)).getStatus()).isEqualTo("POSTED");
        ReconciliationDiagnostics afterXferR = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(afterXferR.isBusinessArMatch()).isTrue();
        assertThat(afterXferR.getBusinessArTotal()).isEqualByComparingTo("60000");

        // R を取り消す → C(50,000) + B(60,000) = 110,000 で一致
        jdbcTemplate.update("UPDATE t_invoice_payment SET cancelled_flag = 1 WHERE id = 9351");
        jdbcTemplate.update("UPDATE t_invoice SET status = '送付済' WHERE id = 9353");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9351L, GlAutoPostingService.EVT_INVOICE_PAYMENT_CANCELLED,
                LocalDate.of(2026, 7, 1), null, 9000L)).getStatus()).isEqualTo("POSTED");
        ReconciliationDiagnostics afterCancelR = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(afterCancelR.isBusinessArMatch()).isTrue();
        assertThat(afterCancelR.getBusinessArTotal()).isEqualByComparingTo("110000");

        // 有効化前の一部振替（P が未計上で 60k, R が 50k）でも backfill は P と R の両方を計上する
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9354, ?, 9301, 'INV-PRE-A', '2026-06', '返還済', 100000, 10000, 110000, '2026-06-30', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, original_invoice_id, deleted_flag) "
                + "VALUES (9355, ?, 9301, 'RET-PRE-A', '2026-06', '送付済', -100000, -10000, -110000, '2026-07-05', 'RETURN', 9354, 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9356, ?, 9301, 'INV-PRE-B', '2026-06', '入金済', 54545, 5455, 60000, '2026-07-05', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9354, 9356, 60000, 0, '2026-07-02', 0)");
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9355, 9354, 50000, 0, '2026-07-02', 0, 9354)");
        autoPostingService.backfill(ENTITY_ID, LocalDate.of(2026, 6, 1), LocalDate.of(2026, 7, 31));
        assertThat(entryService.findActiveEntriesBySourceEvent("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE_PAYMENT, "PAYMENT:9354")).hasSize(1);
        assertThat(entryService.findActiveEntriesBySourceEvent("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE_PAYMENT, "PAYMENT:9355")).hasSize(1);
        assertThat(bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31)).isBusinessArMatch()).isTrue();
    }

    @Test
    void 回2中2低1低2_BP未確認差替の原価保護と月締め停止と法人解決更新と古い取消抑止が機能する() {
        // 中2: 計上済BPが未確認へ戻っても REPLACE で取消を巻き戻し、元の仕訳を残しつつ止まった一覧で月締めを止める
        jdbcTemplate.update("INSERT INTO m_bp_company (id, tenant_id, legal_name, entity_type, status, deleted_flag) "
                + "VALUES (9360, 1, '架空BP3株式会社', 'CORPORATE', 'ACTIVE', 0)");
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, payee_company_name, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, tax_amount_from_invoice, "
                + "service_end_date, invoice_registered_flag, deductible_ratio, company_bears_payment_flag, status, deleted_flag) "
                + "VALUES (9360, 9301, 9360, '架空BP3株式会社', '架空BP3株式会社', 1, 500000, 0.1000, 50000, 550000, 1, 1, '2026-10-31', 1, 1.0000, 1, '未払', 0)");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_BP_PAYMENT, 9360L, GlAutoPostingService.EVT_BP_ACCRUED,
                LocalDate.of(2026, 10, 31), null, 9000L)).getStatus()).isEqualTo("POSTED");

        jdbcTemplate.update("UPDATE t_bp_payment SET amount = 520000, tax_confirmed_flag = 0 WHERE id = 9360");
        GlPostingRequest stopReplace = autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_BP_PAYMENT, 9360L, GlAutoPostingService.EVT_BP_ACCRUAL_REPLACE,
                LocalDate.of(2026, 10, 31), null, 9000L));
        assertThat(stopReplace.getStatus()).isEqualTo("STOPPED");
        assertThat(stopReplace.getReasonCode()).isEqualTo("BP_TAX_UNCONFIRMED");
        // 原仕訳が巻き戻って残っており、10月の締めはPENDINGで止まる
        assertThat(entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_BP_PAYMENT, 9360L, List.of(GlAutoPostingService.EVT_BP_ACCRUED))).hasSize(1);
        assertThat(closingService.getMonthStatus(ENTITY_ID, "2026-10").getBlockers())
                .anyMatch(b -> "PENDING_AUTO_JOURNAL".equals(b.getCode()));

        // 税確認を保存すると旧停止依頼も解消される
        BpPaymentTaxUpdateRequest fixReq = new BpPaymentTaxUpdateRequest();
        fixReq.setServiceEndDate(LocalDate.of(2026, 10, 31));
        fixReq.setTaxAmount(new BigDecimal("52000"));
        fixReq.setCompanyBearsPayment(true);
        fixReq.setVersion(bpVersion(9360L));
        autoPostingService.updateBpPaymentTax(9360L, fixReq);
        autoPostingService.processPendingForTenant("default", 20);
        assertThat(closingService.listPendingItems(ENTITY_ID, "2026-10"))
                .noneMatch(p -> Long.valueOf(9360L).equals(p.getSourceId()) && "PENDING".equals(p.getStatus()));

        // 低1: 全法人の開始日より前の法人未確定データは停止記録を作らずスキップ
        jdbcTemplate.update("UPDATE m_gl_setting SET auto_posting_start_date = '2026-01-01' WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9361, NULL, 9301, 'INV-PRE-NULL', '2025-12', '送付済', 10000, 1000, 11000, '2025-12-31', 'NORMAL', 0)");
        autoPostingService.enqueue("default", null, GlAutoPostingService.SRC_INVOICE, 9361L,
                GlAutoPostingService.EVT_INVOICE_SENT, LocalDate.of(2025, 12, 31), null, 9000L);
        assertThat(closingService.listPendingItems(ENTITY_ID, "2025-12")).isEmpty();

        // 低1: 法人未確定の停止行が後で法人確定して再処理されたら pending 行の legal_entity_id も埋まる
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9362, NULL, 9301, 'INV-FIX-NULL', '2026-10', '送付済', 10000, 1000, 11000, '2026-10-31', 'NORMAL', 0)");
        autoPostingService.enqueue("default", null, GlAutoPostingService.SRC_INVOICE, 9362L,
                GlAutoPostingService.EVT_INVOICE_SENT, LocalDate.of(2026, 10, 31), null, 9000L);
        Long nullReqId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_gl_posting_request WHERE source_id = 9362 AND source_event = 'INVOICE_SENT'", Long.class);
        jdbcTemplate.update("UPDATE t_invoice SET legal_entity_id = ? WHERE id = 9362", ENTITY_ID);
        assertThat(autoPostingService.dispatchRequest(nullReqId).getStatus()).isEqualTo("POSTED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT legal_entity_id FROM t_gl_auto_journal_pending WHERE posting_request_id = ?", Long.class, nullReqId))
                .isEqualTo(ENTITY_ID);

        // 低2: 再送付済みの請求書へ古い EVT_INVOICE_UNSENT が再実行されても売上を取り消さない
        Long staleUnsentId = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9362L, GlAutoPostingService.EVT_INVOICE_UNSENT,
                LocalDate.of(2026, 10, 31), null, 9000L);
        GlPostingRequest unsentAfterResend = autoPostingService.dispatchRequest(staleUnsentId);
        assertThat(unsentAfterResend.getStatus()).isEqualTo("SKIPPED");
        assertThat(unsentAfterResend.getReasonCode()).isEqualTo("INVOICE_RESENT");
        assertThat(entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9362L, List.of(GlAutoPostingService.EVT_INVOICE_SENT))).hasSize(1);

        // #1781: 未送付に戻した後に入金だけが登録され「入金済」になった請求書は、再送付ではないので売上を取り消す
        jdbcTemplate.update("UPDATE t_invoice SET status = '入金済', sent_at = NULL WHERE id = 9362");
        Long unsentThenPaid = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9362L, GlAutoPostingService.EVT_INVOICE_UNSENT,
                LocalDate.of(2026, 10, 31), null, 9000L);
        jdbcTemplate.update("UPDATE t_gl_posting_request SET status = 'PENDING' WHERE id = ?", unsentThenPaid);
        autoPostingService.dispatchRequest(unsentThenPaid);
        assertThat(entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9362L, List.of(GlAutoPostingService.EVT_INVOICE_SENT))).isEmpty();
    }

    @Test
    void 回3高1_開始残高がある開始日より前の請求書が未入金一部入金全額入金でも照合が一致する() {
        // 自動仕訳開始日を 2026-06-01 に設定し、5月分の売掛金 330,000円（3件×110,000円）を開始残高で計上
        jdbcTemplate.update("UPDATE m_gl_setting SET bookkeeping_start_date = '2026-06-01', auto_posting_start_date = '2026-06-01' WHERE legal_entity_id = ?", ENTITY_ID);
        Long arId = jdbcTemplate.queryForObject("SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '1130'", Long.class, ENTITY_ID);
        Long capId = jdbcTemplate.queryForObject("SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '3110'", Long.class, ENTITY_ID);
        LineRequest dLine = new LineRequest();
        dLine.setSide("DEBIT"); dLine.setAccountId(arId); dLine.setAmount(new BigDecimal("330000")); dLine.setSubledgerType("PARTNER"); dLine.setSubledgerName("架空顧客株式会社");
        LineRequest cLine = new LineRequest();
        cLine.setSide("CREDIT"); cLine.setAccountId(capId); cLine.setAmount(new BigDecimal("330000"));
        DraftSaveRequest openReq = new DraftSaveRequest();
        openReq.setLegalEntityId(ENTITY_ID);
        openReq.setTransactionDate(LocalDate.of(2026, 6, 1));
        openReq.setEntryType("OPENING");
        openReq.setSummary("期首開始残高");
        openReq.setLines(List.of(dLine, cLine));
        entryService.postDirect(openReq);

        // 5月分の請求書3件（いずれも開始日前で自動仕訳されない）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) VALUES "
                + "(9370, ?, 9301, 'INV-PRE-FULL', '2026-05', '入金済', 100000, 10000, 110000, '2026-06-02', 'NORMAL', 0),"
                + "(9371, ?, 9301, 'INV-PRE-PART', '2026-05', '一部入金', 100000, 10000, 110000, '2026-06-02', 'NORMAL', 0),"
                + "(9372, ?, 9301, 'INV-PRE-UNPD', '2026-05', '送付済', 100000, 10000, 110000, '2026-06-02', 'NORMAL', 0)",
                ENTITY_ID, ENTITY_ID, ENTITY_ID);
        // 6/25 に全額入金(110,000) と一部入金(40,000) を計上（残高期待: 0 + 70,000 + 110,000 = 180,000）
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) VALUES "
                + "(9370, 9370, 110000, 0, '2026-06-25', 0),"
                + "(9371, 9371, 40000, 0, '2026-06-25', 0)");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9370L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 6, 25), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9371L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 6, 25), null, 9000L)).getStatus()).isEqualTo("POSTED");

        ReconciliationDiagnostics diag = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 6, 30));
        assertThat(diag.isBusinessArMatch()).isTrue();
        assertThat(diag.getArMismatches()).isEmpty();
        assertThat(diag.getBusinessArTotal()).isEqualByComparingTo("180000");
        assertThat(diag.getGlArBalance()).isEqualByComparingTo("180000");
    }

    @Test
    void 回3中1低1_全額振替の後の一部振替と停止取消後の金額変更再送付が正しく一致する() {
        // 中1: A(110k) 全額返還 -> B(110k) へ全額振替 -> B 全額返還 -> C(60k) へ一部振替(残額R=50kがBに残る)
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) VALUES "
                + "(9380, ?, 9301, 'INV-CH-A', '2026-06', '返還済', 100000, 10000, 110000, '2026-06-30', 'NORMAL', 0),"
                + "(9382, ?, 9301, 'INV-CH-B', '2026-06', '返還済', 100000, 10000, 110000, '2026-07-05', 'NORMAL', 0),"
                + "(9384, ?, 9301, 'INV-CH-C', '2026-06', '入金済', 54545, 5455, 60000, '2026-07-10', 'NORMAL', 0)",
                ENTITY_ID, ENTITY_ID, ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, original_invoice_id, deleted_flag) VALUES "
                + "(9381, ?, 9301, 'RET-CH-A', '2026-06', '送付済', -100000, -10000, -110000, '2026-07-05', 'RETURN', 9380, 0),"
                + "(9383, ?, 9301, 'RET-CH-B', '2026-06', '送付済', -100000, -10000, -110000, '2026-07-10', 'RETURN', 9382, 0)",
                ENTITY_ID, ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9380, 9380, 110000, 0, '2026-07-01', 0)");

        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9380L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 6, 30), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9380L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 7, 1), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_RETURN, 9381L, GlAutoPostingService.EVT_INVOICE_RETURN_SENT,
                LocalDate.of(2026, 7, 5), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9382L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 7, 5), null, 9000L)).getStatus()).isEqualTo("POSTED");

        // 1回目: A -> B 全額振替
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9382 WHERE id = 9380");
        String xferAB = "{\"paymentId\":9380,\"oldInvoiceId\":9380,\"newInvoiceId\":9382,\"amount\":\"110000\",\"transferDate\":\"2026-07-01\"}";
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, 9382L, "XFER:9380:9380",
                LocalDate.of(2026, 7, 1), xferAB, 9000L)).getStatus()).isEqualTo("POSTED");

        // 2回目: B -> C 一部振替（P=60k→C, R=50k→B）で旧 XFER:9380:9380 も同時に取り消される
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_RETURN, 9383L, GlAutoPostingService.EVT_INVOICE_RETURN_SENT,
                LocalDate.of(2026, 7, 10), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9384L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 7, 10), null, 9000L)).getStatus()).isEqualTo("POSTED");
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9384, amount = 60000 WHERE id = 9380");
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9381, 9382, 50000, 0, '2026-07-01', 0, 9380)");
        String splitBC = "{\"paymentId\":9380,\"oldInvoiceId\":9382,\"newInvoiceId\":9384,\"amount\":\"60000\","
                + "\"movedAmount\":\"60000\",\"movedFee\":\"0\",\"remAmount\":\"50000\",\"remFee\":\"0\","
                + "\"bankAccountId\":null,\"isPartial\":true,\"remainderPaymentId\":9381,\"transferDate\":\"2026-07-01\"}";
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, 9384L, "XFER:9380:9382",
                LocalDate.of(2026, 7, 1), splitBC, 9000L)).getStatus()).isEqualTo("POSTED");

        // A(0), B(-50,000), C(0) で完全一致
        ReconciliationDiagnostics afterChain = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(afterChain.isBusinessArMatch()).isTrue();
        assertThat(afterChain.getArMismatches()).isEmpty();
        assertThat(afterChain.getBusinessArTotal()).isEqualByComparingTo("-50000");

        // 低1: 取消依頼が STOPPED のまま金額変更＋再送付されたら新額へ差し替え、旧取消依頼も解消する
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) "
                + "VALUES (9385, ?, 9301, 'INV-RESEND-CHG', '2026-10', '送付済', 100000, 10000, 110000, '2026-10-31', 'NORMAL', 0)", ENTITY_ID);
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9385L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 10, 31), null, 9000L)).getStatus()).isEqualTo("POSTED");
        // 未送付に戻した取消依頼が STOPPED のまま残る状態を模擬
        Long stoppedUnsent = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9385L, GlAutoPostingService.EVT_INVOICE_UNSENT,
                LocalDate.of(2026, 10, 31), null, 9000L);
        jdbcTemplate.update("UPDATE t_gl_posting_request SET status = 'STOPPED' WHERE id = ?", stoppedUnsent);
        jdbcTemplate.update("INSERT INTO t_gl_auto_journal_pending (tenant_id, legal_entity_id, work_month, source_type, source_id, source_event, posting_request_id, reason_code, reason_message, status) "
                + "VALUES ('default', ?, '2026-10', 'INVOICE', 9385, 'INVOICE_UNSENT', ?, 'TEST_STOP', '模擬停止', 'PENDING')", ENTITY_ID, stoppedUnsent);

        // 金額を 132,000円へ修正して再送付 → 旧110k取消＋新132k計上＋旧停止依頼解消
        jdbcTemplate.update("UPDATE t_invoice SET subtotal = 120000, tax = 12000, total = 132000, status = '送付済' WHERE id = 9385");
        GlPostingRequest resendReq = autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9385L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 10, 31), null, 9000L));
        assertThat(resendReq.getStatus()).isEqualTo("POSTED");
        List<Long> active9385 = entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE, 9385L, List.of(GlAutoPostingService.EVT_INVOICE_SENT));
        assertThat(active9385).hasSize(1);
        assertThat(entryService.getEntry(active9385.get(0)).getTotalDebit()).isEqualByComparingTo("132000");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM t_gl_posting_request WHERE id = ?", String.class, stoppedUnsent))
                .isEqualTo("SKIPPED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM t_gl_auto_journal_pending WHERE posting_request_id = ?", String.class, stoppedUnsent))
                .isEqualTo("RESOLVED");
    }

    @Test
    void 回4中1中2低1_開始日前後月非計上と開始日前入金の振替と旧振替停止解消が一致する() {
        // 中1: 記帳開始日 2026-04-01、自動仕訳開始日 2026-06-01。4/30照合に5/31計上の未仕訳請求書を含めない
        jdbcTemplate.update("UPDATE m_gl_setting SET bookkeeping_start_date = '2026-04-01', auto_posting_start_date = '2026-06-01' WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) VALUES "
                + "(9390, ?, 9301, 'INV-R4-MAY', '2026-05', '送付済', 100000, 10000, 110000, '2026-05-31', 'NORMAL', 0)", ENTITY_ID);
        ReconciliationDiagnostics aprDiag = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 4, 30));
        assertThat(aprDiag.isBusinessArMatch()).isTrue();
        assertThat(aprDiag.getBusinessArTotal()).isEqualByComparingTo("0");
        jdbcTemplate.update("DELETE FROM t_invoice WHERE id = 9390");

        // 中2: 開始日(6/1)前の4月請求 A(110k) が 5/25 入金済 → 6/10 に全額返還して B(110k) を再請求
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) VALUES "
                + "(9391, ?, 9301, 'INV-R4-APR', '2026-04', '返還済', 100000, 10000, 110000, '2026-04-30', 'NORMAL', 0),"
                + "(9393, ?, 9301, 'INV-R4-B', '2026-04', '入金済', 100000, 10000, 110000, '2026-06-10', 'NORMAL', 0)",
                ENTITY_ID, ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, original_invoice_id, deleted_flag) VALUES "
                + "(9392, ?, 9301, 'RET-R4-APR', '2026-04', '送付済', -100000, -10000, -110000, '2026-06-10', 'RETURN', 9391, 0)", ENTITY_ID);
        // GlRevenueDateResolver が再請求書 9393 の計上日を返還日 2026-06-10 と解決できるよう明細の work_record_id を揃える
        jdbcTemplate.update("INSERT INTO t_invoice_item (invoice_id, work_record_id, line_type, line_no, item_name, quantity, unit_price, amount, tax_category, work_period_from, work_period_to) VALUES "
                + "(9391, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-04-01', '2026-04-30'),"
                + "(9393, 9301, 'BASE', 1, 'SES支援', 1, 100000, 100000, '10', '2026-04-01', '2026-04-30')");
        // 5/25 の開始日前入金が B へ移っている状態
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9391, 9393, 110000, 0, '2026-05-25', 0)");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_RETURN, 9392L, GlAutoPostingService.EVT_INVOICE_RETURN_SENT,
                LocalDate.of(2026, 6, 10), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9393L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 6, 10), null, 9000L)).getStatus()).isEqualTo("POSTED");
        // 開始日前入金を振替えた 6/30 時点でも B の請求書別比較が一致し、合計 0 = 0
        ReconciliationDiagnostics juneDiag = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 6, 30));
        assertThat(juneDiag.isBusinessArMatch()).isTrue();
        assertThat(juneDiag.getArMismatches()).isEmpty();
        assertThat(juneDiag.getBusinessArTotal()).isEqualByComparingTo("0");

        // 低1: 全額振替 XFER:P:A が STOPPED のまま後続の一部振替分割が成功したら、古い XFER:P:A は SUPERSEDED/RESOLVED になる
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) VALUES "
                + "(9394, ?, 9301, 'INV-R4-X-A', '2026-06', '返還済', 100000, 10000, 110000, '2026-06-30', 'NORMAL', 0),"
                + "(9395, ?, 9301, 'INV-R4-X-B', '2026-06', '入金済', 54545, 5455, 60000, '2026-07-05', 'NORMAL', 0)",
                ENTITY_ID, ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) VALUES "
                + "(9394, 9394, 110000, 0, '2026-07-01', 0)");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9394L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 7, 1), null, 9000L)).getStatus()).isEqualTo("POSTED");

        // 古い全額振替 XFER:9394:9394 が STOPPED の状態を作る
        String oldFullPayload = "{\"paymentId\":9394,\"oldInvoiceId\":9394,\"newInvoiceId\":9395,\"amount\":\"110000\",\"transferDate\":\"2026-07-01\"}";
        Long oldXferId = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, 9395L, "XFER:9394:9394",
                LocalDate.of(2026, 7, 1), oldFullPayload, 9000L);
        jdbcTemplate.update("UPDATE t_gl_posting_request SET status = 'STOPPED' WHERE id = ?", oldXferId);
        jdbcTemplate.update("INSERT INTO t_gl_auto_journal_pending (tenant_id, legal_entity_id, work_month, source_type, source_id, source_event, posting_request_id, reason_code, reason_message, status) "
                + "VALUES ('default', ?, '2026-07', 'INVOICE_PAYMENT_TRANSFER', 9395, 'XFER:9394:9394', ?, 'TEST_STOP', '模擬停止', 'PENDING')", ENTITY_ID, oldXferId);

        // 後続の一部振替分割（P=60k→9395, R=50k→9394）を実行
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9395, amount = 60000 WHERE id = 9394");
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9395, 9394, 50000, 0, '2026-07-01', 0, 9394)");
        String splitPayload = "{\"paymentId\":9394,\"oldInvoiceId\":9394,\"newInvoiceId\":9395,\"amount\":\"60000\","
                + "\"movedAmount\":\"60000\",\"movedFee\":\"0\",\"remAmount\":\"50000\",\"remFee\":\"0\","
                + "\"bankAccountId\":null,\"isPartial\":true,\"remainderPaymentId\":9395,\"transferDate\":\"2026-07-01\"}";
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, 9395L, "XFER:9394:9394",
                LocalDate.of(2026, 7, 1), splitPayload, 9000L)).getStatus()).isEqualTo("POSTED");

        assertThat(jdbcTemplate.queryForObject("SELECT status FROM t_gl_posting_request WHERE id = ?", String.class, oldXferId))
                .isEqualTo("SKIPPED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM t_gl_auto_journal_pending WHERE posting_request_id = ?", String.class, oldXferId))
                .isEqualTo("RESOLVED");
    }

    private Long enqueueTransfer(long newInvoiceId, String event, String payload) {
        return autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, newInvoiceId, event,
                LocalDate.of(2026, 7, 1), payload, 9000L);
    }

    private static String splitPayload(long payment, long from, long to, String moved, long remainder, String rem) {
        return "{\"paymentId\":" + payment + ",\"oldInvoiceId\":" + from + ",\"newInvoiceId\":" + to
                + ",\"amount\":\"" + moved + "\",\"movedAmount\":\"" + moved + "\",\"movedFee\":\"0\","
                + "\"remAmount\":\"" + rem + "\",\"remFee\":\"0\",\"bankAccountId\":null,\"isPartial\":true,"
                + "\"remainderPaymentId\":" + remainder + ",\"transferDate\":\"2026-07-01\"}";
    }

    private BigDecimal activePaymentAmount(long paymentId) {
        return entryService.findActiveEntriesBySourceEvent("default", ENTITY_ID,
                        GlAutoPostingService.SRC_INVOICE_PAYMENT, "PAYMENT:" + paymentId).stream()
                .map(e -> entryService.getEntry(e.getId()).getTotalDebit())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Test
    void 止まった一部振替がある間は後の振替も止め古い順に処理すると残額が抜けない_1584() {
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) VALUES "
                + "(9600, ?, 9301, 'INV-1584-A', '2026-06', '返還済', 100000, 10000, 110000, '2026-06-30', 'NORMAL', 0),"
                + "(9601, ?, 9301, 'INV-1584-B', '2026-06', '返還済', 54545, 5455, 60000, '2026-07-05', 'NORMAL', 0),"
                + "(9602, ?, 9301, 'INV-1584-C', '2026-06', '入金済', 18182, 1818, 20000, '2026-07-10', 'NORMAL', 0)",
                ENTITY_ID, ENTITY_ID, ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9600, 9600, 110000, 0, '2026-07-01', 0)");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9600L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 7, 1), null, 9000L)).getStatus()).isEqualTo("POSTED");

        // 1回目 A→B（P=60k, 残 R1=50k）が止まったまま
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9601, amount = 60000 WHERE id = 9600");
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9601, 9600, 50000, 0, '2026-07-01', 0, 9600)");
        Long first = enqueueTransfer(9601L, "XFER:9600:9600", splitPayload(9600, 9600, 9601, "60000", 9601, "50000"));
        jdbcTemplate.update("UPDATE t_gl_posting_request SET status = 'STOPPED' WHERE id = ?", first);

        // 2回目 B→C（P=20k, 残 R2=40k）は、前の一部振替を飛ばさずに止まる
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9602, amount = 20000 WHERE id = 9600");
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9602, 9601, 40000, 0, '2026-07-01', 0, 9600)");
        Long second = enqueueTransfer(9602L, "XFER:9600:9601", splitPayload(9600, 9601, 9602, "20000", 9602, "40000"));
        GlPostingRequest blocked = autoPostingService.dispatchRequest(second);
        assertThat(blocked.getStatus()).isEqualTo("STOPPED");
        assertThat(blocked.getReasonCode()).isEqualTo("PRIOR_TRANSFER_UNRESOLVED");
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM t_gl_posting_request WHERE id = ?", String.class, first))
                .isEqualTo("STOPPED");
        assertThat(activePaymentAmount(9600)).isEqualByComparingTo("110000");

        // 古い順に再実行すると P=20k・R1=50k・R2=40k がそろい、合計 110k が残る
        assertThat(autoPostingService.dispatchRequest(first).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(second).getStatus()).isEqualTo("POSTED");
        assertThat(activePaymentAmount(9600)).isEqualByComparingTo("20000");
        assertThat(activePaymentAmount(9601)).isEqualByComparingTo("50000");
        assertThat(activePaymentAmount(9602)).isEqualByComparingTo("40000");
    }

    /** #1890: 止まった一部振替の残額の入金が次の請求書へ移る時も、元の依頼が終わるまで飛ばさずに止める。 */
    @Test
    void 止まった一部振替の残額が次の請求書へ移る時も止め順に処理すると移った先に残る_1890() {
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) VALUES "
                + "(9620, ?, 9301, 'INV-1890-A', '2026-06', '返還済', 1450000, 145000, 1595000, '2026-06-30', 'NORMAL', 0),"
                + "(9621, ?, 9301, 'INV-1890-B', '2026-06', '入金済', 800000, 80000, 880000, '2026-07-05', 'NORMAL', 0),"
                + "(9622, ?, 9301, 'INV-1890-C', '2026-06', '一部入金', 650000, 65000, 715000, '2026-07-10', 'NORMAL', 0)",
                ENTITY_ID, ENTITY_ID, ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9620, 9620, 1000000, 0, '2026-07-01', 0)");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9620L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 7, 1), null, 9000L)).getStatus()).isEqualTo("POSTED");

        // 1回目 A→B（P=880k、残額 R=120k は A）が止まったまま
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9621, amount = 880000 WHERE id = 9620");
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag, transfer_source_payment_id) "
                + "VALUES (9621, 9620, 120000, 0, '2026-07-01', 0, 9620)");
        Long first = enqueueTransfer(9621L, "XFER:9620:9620", splitPayload(9620, 9620, 9621, "880000", 9621, "120000"));
        jdbcTemplate.update("UPDATE t_gl_posting_request SET status = 'STOPPED' WHERE id = ?", first);

        // 2回目 残額 R の全額を A→C
        jdbcTemplate.update("UPDATE t_invoice_payment SET invoice_id = 9622 WHERE id = 9621");
        Long second = enqueueTransfer(9622L, "XFER:9621:9620", "{\"paymentId\":9621,\"oldInvoiceId\":9620,\"newInvoiceId\":9622,"
                + "\"amount\":\"120000\",\"isPartial\":false,\"remainderPaymentId\":null,\"transferDate\":\"2026-07-01\"}");
        GlPostingRequest blocked = autoPostingService.dispatchRequest(second);
        assertThat(blocked.getStatus()).isEqualTo("STOPPED");
        assertThat(blocked.getReasonCode()).isEqualTo("PRIOR_TRANSFER_UNRESOLVED");

        // 元の依頼を再実行してから、この依頼を再実行すると C に残る
        assertThat(autoPostingService.dispatchRequest(first).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(second).getStatus()).isEqualTo("POSTED");
        assertThat(activePaymentAmount(9620)).isEqualByComparingTo("880000");
        assertThat(activePaymentAmount(9621)).isEqualByComparingTo("120000");
        assertThat(entryService.findActiveEntriesBySourceEvent("default", ENTITY_ID,
                GlAutoPostingService.SRC_INVOICE_PAYMENT_TRANSFER, "XFER:9621:9620")).hasSize(1);
        ReconciliationDiagnostics diag = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        // 会計の残高: 残額の入金は A に残らず C に移る（売上はこのテストでは計上していない）
        assertThat(diag.getArMismatches()).filteredOn(m -> m.getInvoiceNo().startsWith("INV-1890"))
                .extracting(m -> m.getInvoiceNo() + "=" + m.getGlBalance().stripTrailingZeros().toPlainString())
                .containsExactlyInAnyOrder("INV-1890-A=0", "INV-1890-B=-880000", "INV-1890-C=-120000");
    }

    @Test
    void 仕訳済みの入金は開始日を後ろへ変えても開始日より前に数えない_1585() {
        jdbcTemplate.update("UPDATE m_gl_setting SET auto_posting_start_date = '2026-06-01' WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, invoice_type, deleted_flag) VALUES "
                + "(9610, ?, 9301, 'INV-1585', '2026-06', '入金済', 100000, 10000, 110000, '2026-06-30', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, amount, fee, paid_date, cancelled_flag) "
                + "VALUES (9610, 9610, 110000, 0, '2026-06-10', 0)");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE, 9610L, GlAutoPostingService.EVT_INVOICE_SENT,
                LocalDate.of(2026, 6, 30), null, 9000L)).getStatus()).isEqualTo("POSTED");
        assertThat(autoPostingService.dispatchRequest(autoPostingService.enqueue(
                "default", ENTITY_ID, GlAutoPostingService.SRC_INVOICE_PAYMENT, 9610L, GlAutoPostingService.EVT_INVOICE_PAYMENT_RECEIVED,
                LocalDate.of(2026, 6, 10), null, 9000L)).getStatus()).isEqualTo("POSTED");

        jdbcTemplate.update("UPDATE m_gl_setting SET auto_posting_start_date = '2026-07-01' WHERE legal_entity_id = ?", ENTITY_ID);
        ReconciliationDiagnostics diag = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(diag.getArMismatches()).isEmpty();
        assertThat(diag.isBusinessArMatch()).isTrue();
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
    void pr1607中3_税率と税額が矛盾する税確認は保存できない() {
        jdbcTemplate.update("INSERT INTO m_bp_company (id, tenant_id, legal_name, entity_type, status, deleted_flag) "
                + "VALUES (9302, 1, '架空BP2株式会社', 'CORPORATE', 'ACTIVE', 0)");
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, payee_company_name, "
                + "layer_order, amount, status, tax_confirmed_flag, company_bears_payment_flag, deleted_flag) "
                + "VALUES (9302, 9301, 9302, '架空BP2株式会社', '架空BP2株式会社', 1, 500000, '未払', 0, 1, 0)");

        // 税率10%・税額0円は保存させない（課税仕入10%として送ると税額が食い違う）
        BpPaymentTaxUpdateRequest zeroTax = new BpPaymentTaxUpdateRequest();
        zeroTax.setServiceEndDate(LocalDate.of(2026, 10, 31));
        zeroTax.setTaxRate(new BigDecimal("0.1000"));
        zeroTax.setTaxAmount(BigDecimal.ZERO);
        zeroTax.setCompanyBearsPayment(true);
        zeroTax.setVersion(bpVersion(9302L));
        assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(9302L, zeroTax))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("taxRateAmountMismatch");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT tax_amount FROM t_bp_payment WHERE id = 9302", BigDecimal.class)).isNull();

        // 税率0%なのに税額がある場合も保存させない
        BpPaymentTaxUpdateRequest zeroRate = new BpPaymentTaxUpdateRequest();
        zeroRate.setServiceEndDate(LocalDate.of(2026, 10, 31));
        zeroRate.setTaxRate(BigDecimal.ZERO);
        zeroRate.setTaxAmount(new BigDecimal("50000"));
        zeroRate.setCompanyBearsPayment(true);
        zeroRate.setVersion(bpVersion(9302L));
        assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(9302L, zeroRate))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("taxRateAmountMismatch");

        // 非課税（税率0%・税額0円）は保存できる
        BpPaymentTaxUpdateRequest nonTaxable = new BpPaymentTaxUpdateRequest();
        nonTaxable.setServiceEndDate(LocalDate.of(2026, 10, 31));
        nonTaxable.setTaxRate(BigDecimal.ZERO);
        nonTaxable.setTaxAmount(BigDecimal.ZERO);
        nonTaxable.setCompanyBearsPayment(true);
        nonTaxable.setVersion(bpVersion(9302L));
        var savedNonTaxable = autoPostingService.updateBpPaymentTax(9302L, nonTaxable);
        assertThat(savedNonTaxable.getTaxAmount()).isEqualByComparingTo("0");
        assertThat(savedNonTaxable.getTaxConfirmedFlag()).isEqualTo(1);

        // 通常の課税（税率10%・税額50,000円）も保存できる
        BpPaymentTaxUpdateRequest taxable = new BpPaymentTaxUpdateRequest();
        taxable.setServiceEndDate(LocalDate.of(2026, 10, 31));
        taxable.setTaxRate(new BigDecimal("0.1000"));
        taxable.setTaxAmount(new BigDecimal("50000"));
        taxable.setTaxAmountFromInvoice(true);
        taxable.setCompanyBearsPayment(true);
        taxable.setVersion(bpVersion(9302L));
        var savedTaxable = autoPostingService.updateBpPaymentTax(9302L, taxable);
        assertThat(savedTaxable.getTaxInclusiveAmount()).isEqualByComparingTo("550000");
    }

    /** #1857: 取引先の登録番号が変わった後に手数料だけを保存しても、前の控えと仕訳は変わらない。 */
    @Test
    void 振込手数料だけの保存では登録番号の控えと仕訳を変えない() {
        jdbcTemplate.update("INSERT INTO m_bp_company (id, tenant_id, legal_name, entity_type, status, "
                + "invoice_registration_number, invoice_reg_date, deleted_flag) "
                + "VALUES (9303, 1, '架空BP3株式会社', 'CORPORATE', 'ACTIVE', 'T9999999999999', '2026-12-01', 0)");
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, payee_company_name, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, tax_amount_from_invoice, "
                + "service_end_date, invoice_reg_no_snapshot, invoice_registered_flag, deductible_ratio, company_bears_payment_flag, status, deleted_flag) "
                + "VALUES (9303, 9301, 9303, '架空BP3株式会社', '架空BP3株式会社', 1, 500000, 0.1000, 50000, 550000, 1, 0, "
                + "'2026-10-31', 'T1234567890123', 1, 1.0000, 1, '未払', 0)");
        BpPaymentTaxUpdateRequest req = new BpPaymentTaxUpdateRequest();
        req.setServiceEndDate(LocalDate.of(2026, 10, 31));
        req.setTaxRate(new BigDecimal("0.1"));
        req.setTaxAmount(new BigDecimal("50000"));
        req.setTaxAmountFromInvoice(false);
        req.setCompanyBearsPayment(true);
        req.setBankTransferFee(new BigDecimal("145"));
        req.setVersion(bpVersion(9303L));
        var saved = autoPostingService.updateBpPaymentTax(9303L, req);
        assertThat(saved.getBankTransferFee()).isEqualByComparingTo("145");
        assertThat(saved.getInvoiceRegisteredFlag()).isEqualTo(1);
        assertThat(saved.getInvoiceRegNoSnapshot()).isEqualTo("T1234567890123");
        assertThat(saved.getDeductibleRatio()).isEqualByComparingTo("1");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM t_gl_posting_request WHERE source_type = 'BP_PAYMENT' "
                + "AND source_id = 9303", Integer.class)).isZero();

        // 税額を直しても、役務提供終了日が同じなら登録の判定は引き継ぐ
        req.setTaxAmount(new BigDecimal("49999"));
        req.setVersion(bpVersion(9303L));
        saved = autoPostingService.updateBpPaymentTax(9303L, req);
        assertThat(saved.getTaxInclusiveAmount()).isEqualByComparingTo("549999");
        assertThat(saved.getInvoiceRegisteredFlag()).isEqualTo(1);

        // 判定し直すのは、人が明示した時だけ
        req.setRecheckRegistration(true);
        req.setVersion(bpVersion(9303L));
        saved = autoPostingService.updateBpPaymentTax(9303L, req);
        assertThat(saved.getInvoiceRegisteredFlag()).isZero();
        assertThat(saved.getInvoiceRegNoSnapshot()).isEqualTo("T9999999999999");
    }

    private Integer bpVersion(long id) {
        return jdbcTemplate.queryForObject("SELECT version FROM t_bp_payment WHERE id = ?", Integer.class, id);
    }

    /** #1902: 画面を開いた後にほかの人が直した支払は、税の保存で上書きせず知らせる。 */
    @Test
    void ほかの人が先に直した支払の税は古い画面から上書きできない_1902() {
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, payee_company_name, layer_order, amount, tax_rate, tax_amount, "
                + "tax_inclusive_amount, tax_confirmed_flag, tax_amount_from_invoice, service_end_date, invoice_registered_flag, "
                + "deductible_ratio, company_bears_payment_flag, status, deleted_flag) "
                + "VALUES (9304, 9301, '架空BP4株式会社', 1, 500000, 0.1000, 50000, 550000, 1, 0, '2026-10-31', 1, 1.0000, 1, '未払', 0)");
        Integer opened = bpVersion(9304L);
        BpPaymentTaxUpdateRequest first = taxRequest(opened, "49999", "0");
        autoPostingService.updateBpPaymentTax(9304L, first);

        for (Integer stale : new Integer[] {opened, null}) {
            assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(9304L, taxRequest(stale, "49998", "0")))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("optimisticLock");
        }
        // 手数料だけの違いも、古い画面からは保存しない
        assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(9304L, taxRequest(opened, "49999", "145")))
                .isInstanceOf(BusinessException.class).hasMessageContaining("optimisticLock");
        // 同じ保存の 2 回目は通し、何も変えない
        Integer saved = bpVersion(9304L);
        assertThat(autoPostingService.updateBpPaymentTax(9304L, first).getTaxAmount()).isEqualByComparingTo("49999");
        assertThat(bpVersion(9304L)).isEqualTo(saved);
        // 読み直した画面からは保存できる
        assertThat(autoPostingService.updateBpPaymentTax(9304L, taxRequest(saved, "49998", "0")).getTaxAmount())
                .isEqualByComparingTo("49998");
    }

    /** #1906: 原価を税込で入れた支払は、税抜に直せる。合計は変わらず、仕訳も税込額のまま計上する。 */
    @Test
    void 税込で入れた支払を税抜と税に分けて保存できる_1906() {
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, payee_company_name, layer_order, amount, tax_rate, tax_amount, "
                + "tax_inclusive_amount, tax_confirmed_flag, tax_amount_from_invoice, service_end_date, invoice_registered_flag, "
                + "deductible_ratio, company_bears_payment_flag, status, deleted_flag) "
                + "VALUES (9305, 9301, '架空BP5株式会社', 1, 500000, 0.1000, 50000, 550000, 1, 0, '2026-10-31', 1, 1.0000, 1, '未払', 0)");
        BpPaymentTaxUpdateRequest req = taxRequest(bpVersion(9305L), "45454", "0");
        req.setAmount(new BigDecimal("454546"));
        var saved = autoPostingService.updateBpPaymentTax(9305L, req);
        assertThat(saved.getAmount()).isEqualByComparingTo("454546");
        assertThat(saved.getTaxAmount()).isEqualByComparingTo("45454");
        assertThat(saved.getTaxInclusiveAmount()).isEqualByComparingTo("500000");
        assertThat(saved.getTaxConfirmedFlag()).isEqualTo(1);
        // freee の送信・プレビュー・支払同期が使う計算でも、税を足し直さない
        assertThat(new com.ses.service.accounting.BpPurchaseAmountResolver(null).resolve(saved).taxInclusiveAmount())
                .isEqualByComparingTo("500000");
        autoPostingService.processPendingForTenant("default", 20);
        List<Long> entries = entryService.findActiveEntryIdsBySource("default", ENTITY_ID,
                GlAutoPostingService.SRC_BP_PAYMENT, 9305L, List.of(GlAutoPostingService.EVT_BP_ACCRUED));
        assertThat(entries).hasSize(1);
        assertThat(entryService.getEntry(entries.get(0)).getTotalDebit()).isEqualByComparingTo("500000");

        // 同じ保存の 2 回目は通す。古い版で違う金額は断る
        assertThat(autoPostingService.updateBpPaymentTax(9305L, req).getVersion()).isEqualTo(saved.getVersion());
        req.setAmount(new BigDecimal("454545"));
        assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(9305L, req))
                .isInstanceOf(BusinessException.class).hasMessageContaining("optimisticLock");

        // 0 円以下・円未満・桁あふれは断る
        req.setVersion(saved.getVersion());
        for (String invalid : new String[] {"0", "-1", "100.5", "1000000000000"}) {
            req.setAmount(new BigDecimal(invalid));
            assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(9305L, req))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("amountInvalid");
        }

        // 月次締めの後は、税抜金額を変えられない
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month = '2026-10'");
        jdbcTemplate.update("INSERT INTO t_monthly_closing (tenant_id, work_month, confirmed_at) VALUES ('default', '2026-10', CURRENT_TIMESTAMP)");
        req.setAmount(new BigDecimal("454000"));
        assertThatThrownBy(() -> autoPostingService.updateBpPaymentTax(9305L, req))
                .isInstanceOf(BusinessException.class).hasMessageContaining("hardLocked");
        assertThat(jdbcTemplate.queryForObject("SELECT amount FROM t_bp_payment WHERE id = 9305", BigDecimal.class))
                .isEqualByComparingTo("454546");
    }

    private static BpPaymentTaxUpdateRequest taxRequest(Integer version, String taxAmount, String fee) {
        BpPaymentTaxUpdateRequest req = new BpPaymentTaxUpdateRequest();
        req.setVersion(version);
        req.setServiceEndDate(LocalDate.of(2026, 10, 31));
        req.setTaxRate(new BigDecimal("0.1"));
        req.setTaxAmount(new BigDecimal(taxAmount));
        req.setTaxAmountFromInvoice(false);
        req.setCompanyBearsPayment(true);
        req.setBankTransferFee(new BigDecimal(fee));
        return req;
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
        req.setVersion(bpVersion(9302L));
        var updated = autoPostingService.updateBpPaymentTax(9302L, req);
        assertThat(updated.getPaidBankAccountId()).isEqualTo(9301L);

        // 支払済は409で拒否（中4）
        jdbcTemplate.update("UPDATE t_bp_payment SET status = '支払済' WHERE id = 9302");
        req.setVersion(bpVersion(9302L));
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
    void 経費1662_申請中の会計情報保存はversionを進めず承認競合にしない() {
        // 申請中（承認前）の経費。承認snapshotはこのversionを保持している想定。
        jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, amount, "
                + "description, status, version, deleted_flag) "
                + "VALUES (9312, 9301, 'EX-9312', '2026-10-20', '交通費', 11000, '移動費', '申請中', 5, 0)");
        ExpenseAccountingConfirmRequest ec = new ExpenseAccountingConfirmRequest();
        ec.setExpenseAccountCode("6150");
        ec.setTaxCode("PUR_10_LEDGER_ONLY");
        ec.setTaxAmount(new BigDecimal("1000"));
        ec.setLedgerOnlyReason("PUBLIC_TRANSIT");
        ec.setCounterpartyName("テスト交通");
        var saved = autoPostingService.confirmExpenseAccounting(9312L, ec);
        // 会計専用項目は保存されるが、承認対象versionは据え置き（競合にならない）
        assertThat(saved.getExpenseAccountCode()).isEqualTo("6150");
        assertThat(saved.getLedgerOnlyReason()).isEqualTo("PUBLIC_TRANSIT");
        assertThat(saved.getVersion()).isEqualTo(5);
        assertThat(saved.getAmount()).isEqualByComparingTo("11000");

        // 承認済（計上前でも）は従来どおりversionを進める
        jdbcTemplate.update("UPDATE t_expense_request SET status = '承認済' WHERE id = 9312");
        var afterApproval = autoPostingService.confirmExpenseAccounting(9312L, ec);
        assertThat(afterApproval.getVersion()).isEqualTo(6);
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

    /** #1828: 空欄・無効な科目は保存せず、設定済みの科目を残す。 */
    @Test
    void 仕訳ルールは空欄と無効な科目を受け付けない() {
        com.ses.dto.gl.GlAutoPostingDtos.PostingRuleUpdateRequest request =
                new com.ses.dto.gl.GlAutoPostingDtos.PostingRuleUpdateRequest();
        request.setLegalEntityId(ENTITY_ID);
        request.setDebitAccountCode("1130");
        request.setCreditAccountCode("4110");
        autoPostingService.updatePostingRule("AR_REVENUE_10", request);

        request.setCreditAccountCode(" ");
        assertThatThrownBy(() -> autoPostingService.updatePostingRule("AR_REVENUE_10", request))
                .isInstanceOfSatisfying(com.ses.common.exception.BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.gl.postingRule.accountRequired"));
        jdbcTemplate.update("UPDATE m_gl_account SET enabled = 0 WHERE legal_entity_id = ? AND code = '6180'", ENTITY_ID);
        request.setCreditAccountCode("6180");
        assertThatThrownBy(() -> autoPostingService.updatePostingRule("AR_REVENUE_10", request))
                .isInstanceOfSatisfying(com.ses.common.exception.BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.gl.postingRule.accountDisabled"));
        assertThat(autoPostingService.listPostingRules(ENTITY_ID))
                .filteredOn(r -> "AR_REVENUE_10".equals(r.getRuleCode()))
                .allSatisfy(r -> assertThat(r.getCreditAccountCode()).isEqualTo("4110"));
    }
}
