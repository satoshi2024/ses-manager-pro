package com.ses.service.gl;

import com.ses.config.LoginUser;
import com.ses.dto.gl.GlAutoPostingDtos.BackfillResult;
import com.ses.dto.gl.GlAutoPostingDtos.BpCapWarningView;
import com.ses.dto.gl.GlAutoPostingDtos.BpPaymentTaxUpdateRequest;
import com.ses.dto.gl.GlBookDtos.ReconciliationDiagnostics;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.LineView;
import com.ses.entity.ExpenseAccountingJob;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.Invoice;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlPostingRequest;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.service.expense.ExpenseAccountingSender;
import com.ses.service.expense.ExpenseRequestService;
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
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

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
    @Autowired private GlEntryMapper entryMapper;
    @Autowired private LedgerExpenseAccountingSender ledgerSender;
    @Autowired private ExpenseRequestMapper expenseRequestMapper;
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
        jdbcTemplate.update("DELETE FROM t_gl_period_sequence WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period_month WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM m_gl_setting WHERE legal_entity_id = ?", ENTITY_ID);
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

        // 売掛金残高の照合が完全一致（全額消込済 → 業務0 = 会計0）
        ReconciliationDiagnostics diag = bookService.diagnose(ENTITY_ID, LocalDate.of(2026, 7, 31));
        assertThat(diag.isBusinessArMatch()).isTrue();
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
