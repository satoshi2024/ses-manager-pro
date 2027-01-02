package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlBankStatementDtos.ImportView;
import com.ses.dto.gl.GlBankStatementDtos.LineView;
import com.ses.dto.gl.GlBankStatementDtos.MatchAccountRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchExistingRequest;
import com.ses.dto.gl.GlBankStatementDtos.InvoiceAllocation;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoiceRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchInvoicesRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchPaymentsRequest;
import com.ses.dto.gl.GlBankStatementDtos.MatchTransferRequest;
import com.ses.dto.gl.GlBankStatementDtos.PreviewView;
import com.ses.dto.gl.GlBankStatementDtos.ReconciliationView;
import com.ses.dto.gl.GlBankStatementDtos.RuleSaveRequest;
import com.ses.dto.gl.GlBankStatementDtos.UnlinkRequest;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.invoice.InvoicePaymentCreateRequest;
import com.ses.dto.invoice.InvoicePaymentResponse;
import com.ses.dto.reconciliation.ReconciliationFetchResultDto;
import com.ses.entity.SysUser;
import com.ses.service.InvoiceService;
import com.ses.service.SystemConfigService;
import com.ses.service.billing.PaymentReconciliationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.jdbc.Sql;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * #1573 銀行明細CSV取込・対応づけ・残高照合の H2 結合テスト。
 * 公式見本の形式で、名前・口座番号・金額は架空のものを使う。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Sql(scripts = "/sql/permission-group-seed-cleanup-h2.sql", executionPhase = Sql.ExecutionPhase.AFTER_TEST_CLASS)
class GlBankStatementH2IntegrationTest {

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlBankStatementService bankService;
    @Autowired private GlAutoPostingService autoPostingService;
    @Autowired private GlPeriodClosingService closingService;
    @Autowired private PaymentReconciliationService reconciliationService;
    @Autowired private InvoiceService invoiceService;
    @Autowired private GlEntryService entryService;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private SystemConfigService systemConfigService;

    private static final Long ENTITY_ID = 9401L;
    private static final Long MAIN_ACCOUNT = 9401L;
    private static final Long SUB_ACCOUNT = 9402L;

    /**
     * #1704: setUpで一時的に隠した他法人の組織行ID（AfterEachで復元する）。
     * 復元に失敗しても次のsetUpで失わないようstaticに保持する。
     */
    private static final List<Long> hiddenOrganizationUnitIds = new ArrayList<>();

    private static final String HEADER = String.join(",",
            "顧客名１", "顧客名２", "顧客名３", "顧客名４", "顧客名５",
            "店名", "店番号", "代表電話番号", "科目名", "口座番号",
            "対象日（自）_年", "対象日（自）_月", "対象日（自）_日",
            "対象日（至）_年", "対象日（至）_月", "対象日（至）_日",
            "月", "日", "ご入金", "ご出金", "金種内訳", "摘要", "残高");

    @BeforeEach
    void setUp() {
        loginAdmin();
        cleanFixture();
        // #1704: 管理者の法人は組織マスタの全法人から一意に決まる前提
        // （LegalEntityContextService#requireCurrentLegalEntityId）。
        // 入金登録・入金消込などassertCurrentを通る経路は、他テストが共有H2へ
        // commitした他法人の組織行が残っていると実行順依存で
        // LEGAL_ENTITY_CONTEXT_REQUIREDになる（法人2つ以上で一意に決まらない）。
        // 本クラスは自動仕訳のafterCommitを待つため@Transactionalにできず、
        // GlElectronicBooksH2Test（transaction内だけ隠す）と同じ隠し方を
        // AfterEachでの明示復元と対にして行う。単一fork・直列実行前提。
        List<Long> leftoverIds = jdbcTemplate.queryForList(
                "SELECT id FROM m_organization_unit WHERE legal_entity_id IS NOT NULL "
                        + "AND legal_entity_id <> ? AND deleted_flag = 0",
                Long.class, ENTITY_ID);
        for (Long leftoverId : leftoverIds) {
            if (!hiddenOrganizationUnitIds.contains(leftoverId)) {
                hiddenOrganizationUnitIds.add(leftoverId);
            }
        }
        jdbcTemplate.update("UPDATE m_organization_unit SET deleted_flag = 1 "
                + "WHERE legal_entity_id IS NOT NULL AND legal_entity_id <> ? AND deleted_flag = 0",
                ENTITY_ID);
        jdbcTemplate.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (?, 'GL-BANK', '銀行明細テスト法人', '事業部', '2020-01-01', '有効', 0)", ENTITY_ID);
        // 前提（見える法人はENTITY_IDだけ）を固定し、守りが崩れたらここで落とす。
        assertThat(jdbcTemplate.queryForList(
                "SELECT DISTINCT legal_entity_id FROM m_organization_unit "
                        + "WHERE legal_entity_id IS NOT NULL AND deleted_flag = 0 "
                        + "ORDER BY legal_entity_id",
                Long.class)).containsExactly(ENTITY_ID);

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

        jdbcTemplate.update("INSERT INTO t_issuer_bank_account (id, legal_entity_id, bank_name, branch_name, branch_number, "
                + "account_type, account_number, deposit_source, default_flag, sort_order, deleted_flag) "
                + "VALUES (?, ?, '架空銀行', '東京営業部', '211', '普通', '7654321', 'CSV', 1, 1, 0)",
                MAIN_ACCOUNT, ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_issuer_bank_account (id, legal_entity_id, bank_name, branch_name, branch_number, "
                + "account_type, account_number, deposit_source, default_flag, sort_order, deleted_flag) "
                + "VALUES (?, ?, '架空銀行', '大阪営業部', '212', '普通', '7654322', 'FREEE', 0, 2, 0)",
                SUB_ACCOUNT, ENTITY_ID);
        jdbcTemplate.update("INSERT INTO m_customer (id, tenant_id, legal_entity_id, company_name, company_name_kana, deleted_flag) "
                + "VALUES (9401, 'default', ?, '架空商事株式会社', 'カクウショウジ', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_engineer (id, tenant_id, legal_entity_id, full_name, employment_type, deleted_flag) "
                + "VALUES (9401, 'default', ?, '架空 太郎', '正社員', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_project (id, legal_entity_id, customer_id, project_name, deleted_flag) "
                + "VALUES (9401, ?, 9401, '架空プロジェクト', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_contract (id, tenant_id, legal_entity_id, customer_id, engineer_id, project_id, "
                + "start_date, end_date, selling_price, cost_price, contract_type, deleted_flag) "
                + "VALUES (9401, 'default', ?, 9401, 9401, 9401, '2026-04-01', '2027-03-31', 800000, 500000, '準委任', 0)",
                ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_work_record (id, contract_id, work_month, actual_hours, billing_amount, payment_amount, status) "
                + "VALUES (9401, 9401, '2026-09', 160, 800000, 500000, '確定')");
    }

    @AfterEach
    void clear() {
        try {
            cleanFixture();
        } finally {
            try {
                restoreHiddenOrganizationUnits();
            } finally {
                SecurityContextHolder.clearContext();
            }
        }
    }

    /** #1704: setUpで隠した他法人の組織行を元に戻す（他テストの残存データを消さない）。 */
    private void restoreHiddenOrganizationUnits() {
        if (hiddenOrganizationUnitIds.isEmpty()) {
            return;
        }
        String placeholders = String.join(",",
                java.util.Collections.nCopies(hiddenOrganizationUnitIds.size(), "?"));
        jdbcTemplate.update("UPDATE m_organization_unit SET deleted_flag = 0 WHERE id IN ("
                + placeholders + ")", hiddenOrganizationUnitIds.toArray());
        hiddenOrganizationUnitIds.clear();
    }

    private void cleanFixture() {
        jdbcTemplate.update("DELETE FROM t_approval_request WHERE target_type = 'BP_PAYMENT' AND target_id >= 9400");
        jdbcTemplate.update("DELETE FROM t_bank_statement_line_link");
        jdbcTemplate.update("DELETE FROM t_bank_statement_line");
        jdbcTemplate.update("DELETE FROM t_bank_statement_import");
        jdbcTemplate.update("DELETE FROM m_bank_rule");
        jdbcTemplate.update("DELETE FROM t_bank_deposit");
        jdbcTemplate.update("DELETE FROM t_gl_line");
        jdbcTemplate.update("DELETE FROM t_gl_entry");
        jdbcTemplate.update("DELETE FROM t_gl_auto_journal_pending");
        jdbcTemplate.update("DELETE FROM t_gl_posting_request");
        jdbcTemplate.update("DELETE FROM m_gl_posting_rule WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_invoice_payment");
        jdbcTemplate.update("DELETE FROM t_invoice_item");
        jdbcTemplate.update("DELETE FROM t_invoice");
        jdbcTemplate.update("DELETE FROM t_bp_payment");
        jdbcTemplate.update("DELETE FROM t_expense_request");
        jdbcTemplate.update("DELETE FROM t_work_record");
        jdbcTemplate.update("DELETE FROM t_contract");
        jdbcTemplate.update("DELETE FROM t_engineer WHERE id >= 9400");
        jdbcTemplate.update("DELETE FROM t_project WHERE id >= 9400");
        jdbcTemplate.update("DELETE FROM m_customer WHERE id >= 9400");
        jdbcTemplate.update("DELETE FROM m_gl_master_history WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM m_gl_account WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period_event WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period_sequence WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period_month WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_gl_period WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM m_gl_setting WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM t_issuer_bank_account WHERE legal_entity_id = ?", ENTITY_ID);
        jdbcTemplate.update("DELETE FROM m_organization_unit WHERE legal_entity_id = ?", ENTITY_ID);
    }

    // ---- CSV作成（見本形式・架空データ） ----

    private static String row(String branch, String account, String from, String to,
                              String month, String day, String deposit, String withdrawal,
                              String description, String balance) {
        String[] f = from.split("-");
        String[] t = to.split("-");
        List<String> cols = new ArrayList<>(List.of(
                "", "", "", "", "架空商事　様", "東京営業部", branch, "00-0000-0000", "普通預金", account,
                f[0], f[1], f[2], t[0], t[1], t[2],
                month, day, quote(deposit), quote(withdrawal), "おはじめ", description, quote(balance)));
        return String.join(",", cols);
    }

    private static String quote(String amount) {
        return amount == null || amount.isEmpty() ? "" : "\"" + amount + "\"";
    }

    private static MockMultipartFile csvFile(String name, String... rows) {
        String text = HEADER + "\r\n" + String.join("\r\n", rows) + "\r\n";
        byte[] body = text.getBytes(StandardCharsets.UTF_8);
        byte[] withBom = new byte[body.length + 3];
        withBom[0] = (byte) 0xEF;
        withBom[1] = (byte) 0xBB;
        withBom[2] = (byte) 0xBF;
        System.arraycopy(body, 0, withBom, 3, body.length);
        return new MockMultipartFile("file", name, "text/csv", withBom);
    }

    private static String mainRow(String from, String to, String month, String day,
                                  String deposit, String withdrawal, String description, String balance) {
        return row("211", "7654321", from, to, month, day, deposit, withdrawal, description, balance);
    }

    private Long lineId(String direction, String amount, String txDate) {
        return jdbcTemplate.queryForObject(
                "SELECT id FROM t_bank_statement_line WHERE bank_account_id = ? AND direction = ? "
                        + "AND amount = ? AND tx_date = ? ORDER BY id LIMIT 1",
                Long.class, MAIN_ACCOUNT, direction, new BigDecimal(amount), LocalDate.parse(txDate));
    }

    private long count(String sql, Object... args) {
        Long value = jdbcTemplate.queryForObject(sql, Long.class, args);
        return value == null ? 0 : value;
    }

    @Test
    void 見本取込と確認画面と重複と重なりと0件と元file再取得() throws Exception {
        MockMultipartFile sample = csvFile("sample.csv",
                mainRow("2026-8-21", "2026-8-31", "", "", "", "", "", "¥0"),
                mainRow("2026-8-21", "2026-8-31", "8", "21", "¥10,000", "", "", "¥10,000"),
                mainRow("2026-8-21", "2026-8-31", "8", "31", "", "¥10,000", "振込　トウキヨウ", "¥0"));

        // 取込前の確認では何も保存しない
        PreviewView preview = bankService.preview(MAIN_ACCOUNT, sample);
        assertThat(preview.getLineCount()).isEqualTo(2);
        assertThat(preview.getNewLineCount()).isEqualTo(2);
        assertThat(preview.getOpeningBalance()).isEqualByComparingTo("0");
        assertThat(preview.getClosingBalance()).isEqualByComparingTo("0");
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line")).isZero();
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_import")).isZero();

        ImportView imported = bankService.importStatement(MAIN_ACCOUNT, sample);
        assertThat(imported.getImportedLineCount()).isEqualTo(2);

        // 元fileを同じ中身で落とせる
        byte[] original = bankService.downloadOriginal(imported.getImportId())
                .resource().getInputStream().readAllBytes();
        assertThat(original).isEqualTo(sample.getBytes());

        // 同じfile（SHA-256）は拒む
        assertThatThrownBy(() -> bankService.importStatement(MAIN_ACCOUNT, sample))
                .isInstanceOf(BusinessException.class);
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line")).isEqualTo(2);

        // 1円変えたfile・別の口座のfileは1件も入らない
        MockMultipartFile tampered = csvFile("tampered.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"),
                mainRow("2026-9-1", "2026-9-30", "9", "5", "¥10,001", "", "", "¥10,000"));
        assertThatThrownBy(() -> bankService.importStatement(MAIN_ACCOUNT, tampered))
                .isInstanceOf(BusinessException.class);
        MockMultipartFile otherAccount = csvFile("other.csv",
                row("211", "1111111", "2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"));
        assertThatThrownBy(() -> bankService.importStatement(MAIN_ACCOUNT, otherAccount))
                .isInstanceOf(BusinessException.class);
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_import")).isEqualTo(1);

        // 期間が重なるfile: 明細は2倍にならず、同じ日の同じ額2件は2件のまま残る
        MockMultipartFile overlap = csvFile("overlap.csv",
                mainRow("2026-8-25", "2026-9-10", "", "", "", "", "", "¥10,000"),
                mainRow("2026-8-25", "2026-9-10", "8", "31", "", "¥10,000", "振込　トウキヨウ", "¥0"),
                mainRow("2026-8-25", "2026-9-10", "9", "5", "¥30,000", "", "振込　カ）カクウショウジ", "¥30,000"),
                mainRow("2026-8-25", "2026-9-10", "9", "5", "¥30,000", "", "振込　カ）カクウショウジ", "¥60,000"),
                mainRow("2026-8-25", "2026-9-10", "9", "6", "", "¥145", "振込手数料", "¥59,855"));
        ImportView overlapImported = bankService.importStatement(MAIN_ACCOUNT, overlap);
        assertThat(overlapImported.getImportedLineCount()).isEqualTo(3);
        assertThat(overlapImported.getDuplicateLineCount()).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line WHERE tx_date = '2026-09-05'"))
                .isEqualTo(2);

        // 明細0件の期間も取り込め、残高照合に使える
        MockMultipartFile empty = csvFile("empty.csv",
                mainRow("2026-9-11", "2026-9-30", "", "", "", "", "", "¥59,855"));
        ImportView emptyImported = bankService.importStatement(MAIN_ACCOUNT, empty);
        assertThat(emptyImported.getLineCount()).isZero();
        ReconciliationView rec = bankService.reconcile(MAIN_ACCOUNT, LocalDate.of(2026, 9, 30));
        assertThat(rec.getBankBalance()).isEqualByComparingTo("59855");

        // 続き残高が合わないfileは「間の明細が抜けている」として拒む
        MockMultipartFile gap = csvFile("gap.csv",
                mainRow("2026-10-1", "2026-10-31", "", "", "", "", "", "¥50,000"),
                mainRow("2026-10-1", "2026-10-31", "10", "5", "¥100", "", "", "¥50,100"));
        assertThatThrownBy(() -> bankService.importStatement(MAIN_ACCOUNT, gap))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 入金対応づけ冪等と家賃規則と45円戻りと残高一致() {
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, due_date, invoice_type, deleted_flag) "
                + "VALUES (9401, ?, 9401, 'INV-BANK-001', '2026-08', '送付済', 27273, 2727, 30000, "
                + "'2026-08-31', '2026-09-30', 'NORMAL', 0)", ENTITY_ID);
        RuleSaveRequest rule = new RuleSaveRequest();
        rule.setLegalEntityId(ENTITY_ID);
        rule.setDirection("WITHDRAWAL");
        rule.setPattern("家賃");
        rule.setAccountCode("6200");
        bankService.saveRule(rule);

        bankService.importStatement(MAIN_ACCOUNT, csvFile("sep.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"),
                mainRow("2026-9-1", "2026-9-30", "9", "5", "¥30,000", "", "振込　カ）カクウショウジ", "¥30,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "", "¥20,000", "家賃", "¥10,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "15", "¥45", "", "SMBC ﾌﾘｺﾐﾃｽｳﾘﾖｳﾍﾝｷﾝ202608", "¥10,045")));

        List<LineView> lines = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED", null, null, 50);
        assertThat(lines).hasSize(3);
        // 入金候補（金額＋名前カナ）と家賃規則候補と45円戻り候補が出る
        assertThat(lines.stream().flatMap(l -> l.getCandidates().stream()))
                .anySatisfy(c -> assertThat(c.getType()).isEqualTo("INVOICE"));
        assertThat(lines.stream().flatMap(l -> l.getCandidates().stream()))
                .anySatisfy(c -> assertThat(c.getAccountCode()).isEqualTo("6200"));
        assertThat(lines.stream().flatMap(l -> l.getCandidates().stream()))
                .anySatisfy(c -> {
                    assertThat(c.getNote()).isEqualTo("FEE_REFUND");
                    assertThat(c.getAccountCode()).isEqualTo("6180");
                    assertThat(c.getTaxCode()).isEqualTo("PUR_RETURN_10");
                });

        // 入金: addPayment経由で入金登録と仕訳が1つずつ。もう一度押しても増えない
        Long depositLine = lineId("DEPOSIT", "30000", "2026-09-05");
        MatchInvoiceRequest matchInvoice = new MatchInvoiceRequest();
        matchInvoice.setInvoiceId(9401L);
        bankService.matchInvoice(depositLine, matchInvoice);
        bankService.matchInvoice(depositLine, matchInvoice);
        assertThat(count("SELECT COUNT(*) FROM t_invoice_payment WHERE invoice_id = 9401")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'INVOICE_PAYMENT'")).isEqualTo(1);

        // 家賃: 規則候補の科目で仕訳
        Long rentLine = lineId("WITHDRAWAL", "20000", "2026-09-10");
        MatchAccountRequest rent = new MatchAccountRequest();
        rent.setAccountCode("6200");
        bankService.matchAccount(rentLine, rent);

        // 45円戻り: 戻った日に支払手数料41＋仮払消費税等4の減額
        Long refundLine = lineId("DEPOSIT", "45", "2026-09-15");
        MatchAccountRequest refund = new MatchAccountRequest();
        refund.setAccountCode("6180");
        refund.setTaxCode("PUR_RETURN_10");
        LineView refundView = bankService.matchAccount(refundLine, refund);
        Long refundEntryId = refundView.getGlEntryId();
        assertThat(refundEntryId).isNotNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT amount FROM t_gl_line WHERE entry_id = ? AND account_code = '6180' AND side = 'CREDIT'",
                BigDecimal.class, refundEntryId)).isEqualByComparingTo("41");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT amount FROM t_gl_line WHERE entry_id = ? AND account_code = '1170' AND side = 'CREDIT'",
                BigDecimal.class, refundEntryId)).isEqualByComparingTo("4");

        // 全部処理した月で銀行残高 = 会計残高
        ReconciliationView rec = bankService.reconcile(MAIN_ACCOUNT, LocalDate.of(2026, 9, 30));
        assertThat(rec.getBankBalance()).isEqualByComparingTo("10045");
        assertThat(rec.getGlBalance()).isEqualByComparingTo("10045");
        assertThat(rec.isMatched()).isTrue();
        assertThat(rec.getBankOnlyCount()).isZero();
        assertThat(rec.getGlOnlyCount()).isZero();
    }

    /** #1718: 税区分を空にした規則でも、向きに合う返還の税区分で仕訳になる。合わない税区分は足す時に断る。 */
    @Test
    void 税区分を空にした入金規則は仕入返還で仕訳になり向きの合わない税区分は足す時に断る() {
        RuleSaveRequest rule = new RuleSaveRequest();
        rule.setLegalEntityId(ENTITY_ID);
        rule.setDirection("DEPOSIT");
        rule.setPattern("テスウリヨウモドシ");
        rule.setAccountCode("6180");
        bankService.saveRule(rule);

        bankService.importStatement(MAIN_ACCOUNT, csvFile("refund.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"),
                mainRow("2026-9-1", "2026-9-30", "9", "15", "¥110", "", "テスウリヨウモドシ", "¥110")));
        LineView line = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED", null, null, 50).get(0);
        assertThat(line.getCandidates()).anySatisfy(c -> {
            assertThat(c.getNote()).isEqualTo("RULE");
            assertThat(c.getTaxCode()).isNull();
        });
        MatchAccountRequest request = new MatchAccountRequest();
        request.setAccountCode("6180");
        Long entryId = bankService.matchAccount(lineId("DEPOSIT", "110", "2026-09-15"), request).getGlEntryId();
        assertThat(jdbcTemplate.queryForObject("SELECT amount FROM t_gl_line WHERE entry_id = ? "
                + "AND account_code = '6180' AND side = 'CREDIT' AND tax_code = 'PUR_RETURN_10'",
                BigDecimal.class, entryId)).isEqualByComparingTo("100");
        assertThat(jdbcTemplate.queryForObject("SELECT amount FROM t_gl_line WHERE entry_id = ? "
                + "AND account_code = '1170' AND side = 'CREDIT'",
                BigDecimal.class, entryId)).isEqualByComparingTo("10");

        RuleSaveRequest mismatch = new RuleSaveRequest();
        mismatch.setLegalEntityId(ENTITY_ID);
        mismatch.setDirection("DEPOSIT");
        mismatch.setPattern("ムキチガイ");
        mismatch.setAccountCode("6180");
        mismatch.setTaxCode("PUR_10_INV");
        assertThatThrownBy(() -> bankService.saveRule(mismatch))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.gl.bank.taxDirectionMismatch"));
    }

    @Test
    void 入金候補の手数料上限は入金消込と同じシステム設定を使う() {
        // 残高30000円・入金28500円（差1500円）・名義一致・期日近傍。
        // 既定の上限1000円では手数料候補にならず名義30＋期日20=50点、
        // 設定を2000円に上げると手数料候補40点が加わり90点になる。
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, due_date, invoice_type, deleted_flag) "
                + "VALUES (9401, ?, 9401, 'INV-BANK-FEE', '2026-08', '送付済', 27273, 2727, 30000, "
                + "'2026-08-31', '2026-09-30', 'NORMAL', 0)", ENTITY_ID);
        bankService.importStatement(MAIN_ACCOUNT, csvFile("fee.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"),
                mainRow("2026-9-1", "2026-9-30", "9", "5", "¥28,500", "", "振込　カ）カクウショウジ", "¥28,500")));
        try {
            systemConfigService.put("reconciliation.fee-limit-yen", "1000", "テスト");
            assertThat(invoiceCandidateScore()).isEqualTo(50);
            systemConfigService.put("reconciliation.fee-limit-yen", "2000", "テスト");
            assertThat(invoiceCandidateScore()).isEqualTo(90);
        } finally {
            // 他テストへ影響しないよう既定値へ戻す
            systemConfigService.put("reconciliation.fee-limit-yen", "1000", "テスト");
        }
    }

    private int invoiceCandidateScore() {
        return bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED", null, null, 50).stream()
                .flatMap(l -> l.getCandidates().stream())
                .filter(c -> "INVOICE".equals(c.getType()) && Long.valueOf(9401L).equals(c.getTargetId()))
                .findFirst().orElseThrow().getScore();
    }

    @Test
    void 既支払BPリンクは仕訳を増やさず未払BPと経費と手数料を複数対応できる() {
        // 先に支払済にしたBP支払（仕訳も作成済み）
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, layer_order, payee_company_name, "
                + "bp_company_name_snapshot, amount, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, status, paid_date, paid_bank_account_id, bank_transfer_fee, deleted_flag, version) "
                + "VALUES (9401, 9401, 1, '架空BP株式会社', '架空BP株式会社', 50000, 5000, 55000, 1, 1, "
                + "'支払済', '2026-09-06', ?, 0, 0, 0)", MAIN_ACCOUNT);
        Long requestId = autoPostingService.enqueue("default", ENTITY_ID,
                GlAutoPostingService.SRC_BP_PAYMENT, 9401L, GlAutoPostingService.EVT_BP_PAID,
                LocalDate.of(2026, 9, 6), null, 9000L);
        autoPostingService.dispatchRequest(requestId);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'BP_PAYMENT' "
                + "AND source_event = 'BP_PAYMENT_PAID'")).isEqualTo(1);

        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, layer_order, payee_company_name, "
                + "bp_company_name_snapshot, amount, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, status, bank_transfer_fee, deleted_flag, version) "
                + "VALUES (9402, 9401, 2, '架空BP株式会社', '架空BP株式会社', 40000, 4000, 44000, 1, 1, "
                + "'未払', 0, 0, 0)");
        jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, "
                + "amount, status, deleted_flag, version) "
                + "VALUES (9401, 9401, 'EX-9401', '2026-09-01', '立替経費', 22000, '会計連携済', 0, 0)");

        bankService.importStatement(MAIN_ACCOUNT, csvFile("sep.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥200,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "6", "", "¥55,000", "振込　カクウBP", "¥145,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "20", "", "¥66,345", "振込　カクウBP", "¥78,655")));

        // 既支払BPの出金をつないでも仕訳は増えない
        Long paidLine = lineId("WITHDRAWAL", "55000", "2026-09-06");
        MatchPaymentsRequest paidMatch = new MatchPaymentsRequest();
        paidMatch.setBpPaymentIds(List.of(9401L));
        bankService.matchPayments(paidLine, paidMatch);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'BP_PAYMENT' "
                + "AND source_event = 'BP_PAYMENT_PAID'")).isEqualTo(1);

        // 未払BP＋経費＋手数料345円を1つの出金へ複数対応
        Long multiLine = lineId("WITHDRAWAL", "66345", "2026-09-20");
        MatchPaymentsRequest multi = new MatchPaymentsRequest();
        multi.setBpPaymentIds(List.of(9402L));
        multi.setExpenseIds(List.of(9401L));
        multi.setFeeAmount(new BigDecimal("345"));
        // #1868: 画面では支払済だった相手が未払へ戻っていれば、黙って支払済にせず止める
        multi.setShownPaidBpPaymentIds(List.of(9402L));
        assertThatThrownBy(() -> bankService.matchPayments(multiLine, multi))
                .isInstanceOfSatisfying(BusinessException.class, e -> {
                    assertThat(e.getCode()).isEqualTo(409);
                    assertThat(e.getMessageKey()).isEqualTo("error.gl.bank.paidReverted");
                });
        multi.setShownPaidBpPaymentIds(null);
        multi.setShownPaidExpenseIds(List.of(9401L));
        assertThatThrownBy(() -> bankService.matchPayments(multiLine, multi))
                .isInstanceOfSatisfying(BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.gl.bank.paidReverted"));
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bp_payment WHERE id = 9402", String.class)).isEqualTo("未払");
        multi.setShownPaidExpenseIds(List.of());
        bankService.matchPayments(multiLine, multi);
        bankService.matchPayments(multiLine, multi);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bp_payment WHERE id = 9402", String.class)).isEqualTo("支払済");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT bank_transfer_fee FROM t_bp_payment WHERE id = 9402", BigDecimal.class))
                .isEqualByComparingTo("345");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_expense_request WHERE id = 9401", String.class)).isEqualTo("支払済");
        // BP支払仕訳（手数料行つき）と経費支払仕訳が1つずつ
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'BP_PAYMENT' "
                + "AND source_id = 9402 AND source_event = 'BP_PAYMENT_PAID'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'EXPENSE_REQUEST' "
                + "AND source_event = 'EXPENSE_PAID'")).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_gl_line l INNER JOIN t_gl_entry e ON l.entry_id = e.id "
                + "WHERE e.source_type = 'BP_PAYMENT' AND e.source_id = 9402 AND l.account_code = '6180'"))
                .isEqualTo(1);
    }

    @Test
    void 同BP同額の出金候補は対象月と要員と案件と支払日で区別でき金額不一致は後ろに分けて出る() {
        // #1663: 同じBP会社・同じ金額の支払が対象月違いで複数ある
        jdbcTemplate.update("INSERT INTO t_work_record (id, contract_id, work_month, actual_hours, billing_amount, payment_amount, status) "
                + "VALUES (9402, 9401, '2026-08', 160, 800000, 300000, '確定')");
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, layer_order, payee_company_name, "
                + "bp_company_name_snapshot, amount, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, status, paid_date, bank_transfer_fee, deleted_flag, version) "
                + "VALUES (9410, 9401, 1, '架空BP株式会社', '架空BP株式会社', 300000, 30000, 330000, 1, 1, "
                + "'支払済', '2026-10-30', 0, 0, 0)");
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, layer_order, payee_company_name, "
                + "bp_company_name_snapshot, amount, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, status, bank_transfer_fee, deleted_flag, version) "
                + "VALUES (9411, 9402, 1, '架空BP株式会社', '架空BP株式会社', 300000, 30000, 330000, 1, 1, "
                + "'未払', 0, 0, 0)");
        // 金額の合わない経費を多数置いても金額一致候補が先に出る（不一致は折りたたみ分離）
        for (int i = 0; i < 12; i++) {
            jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, "
                    + "amount, counterparty_name, status, deleted_flag, version) "
                    + "VALUES (?, 9401, ?, '2026-09-01', '立替経費', ?, '架空商店', '会計連携済', 0, 0)",
                    9410 + i, "EX-941" + i, 5500 + i);
        }
        bankService.importStatement(MAIN_ACCOUNT, csvFile("oct.csv",
                mainRow("2026-10-1", "2026-10-31", "", "", "", "", "", "¥1,000,000"),
                mainRow("2026-10-1", "2026-10-31", "10", "30", "", "¥330,000", "振込　カクウBP", "¥670,000"),
                mainRow("2026-10-1", "2026-10-31", "10", "30", "", "¥550,000", "振込　カクウBP", "¥120,000")));

        List<LineView> lines = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED", null, null, 50);
        LineView line330 = lines.stream()
                .filter(l -> l.getAmount().compareTo(new BigDecimal("330000")) == 0).findFirst().orElseThrow();
        var bpCandidates = line330.getCandidates().stream()
                .filter(c -> "BP_PAYMENT".equals(c.getType())).toList();
        assertThat(bpCandidates).hasSize(2);
        assertThat(bpCandidates).allMatch(c -> c.isAmountMatch()
                && "架空 太郎".equals(c.getPersonName())
                && "架空プロジェクト".equals(c.getProjectName()));
        assertThat(bpCandidates.stream().map(c -> c.getTargetMonth()).toList())
                .containsExactlyInAnyOrder("2026-09", "2026-08");
        assertThat(bpCandidates.stream()
                .filter(c -> Long.valueOf(9410L).equals(c.getTargetId())).findFirst().orElseThrow().getDate())
                .isEqualTo(LocalDate.of(2026, 10, 30));
        // 金額一致が金額不一致より前に並び、不一致12件は10件で打ち切られず全て出る
        int firstMismatch = -1;
        for (int i = 0; i < line330.getCandidates().size(); i++) {
            if (!line330.getCandidates().get(i).isAmountMatch()
                    && !"ACCOUNT".equals(line330.getCandidates().get(i).getType())) {
                firstMismatch = i;
                break;
            }
        }
        assertThat(firstMismatch).isGreaterThanOrEqualTo(2);
        assertThat(line330.getCandidates().stream()
                .filter(c -> !c.isAmountMatch() && !"ACCOUNT".equals(c.getType())).count())
                .isEqualTo(12);
        assertThat(line330.isCandidatesTruncated()).isFalse();

        // 550,000円の明細では330,000円のBPも5,500円台の経費も金額不一致として後ろに分けて出る
        LineView line550 = lines.stream()
                .filter(l -> l.getAmount().compareTo(new BigDecimal("550000")) == 0).findFirst().orElseThrow();
        assertThat(line550.getCandidates()).noneMatch(c -> c.isAmountMatch()
                && ("BP_PAYMENT".equals(c.getType()) || "EXPENSE_REQUEST".equals(c.getType())));
        assertThat(line550.getCandidates()).anyMatch(c -> "BP_PAYMENT".equals(c.getType())
                && "2026-09".equals(c.getTargetMonth()) && "架空 太郎".equals(c.getPersonName()));
        assertThat(line550.getCandidates()).anyMatch(c -> "EXPENSE_REQUEST".equals(c.getType())
                && "架空 太郎".equals(c.getPersonName()) && c.getDate() != null);

        // #1900: 候補の区分は画面の表示言語で出す
        for (String[] expected : new String[][] {{"ja", "BP支払 架空BP株式会社", "経費 EX-941", "立替経費"}, {"en", "BP payment 架空BP株式会社", "Expense EX-941", "Reimbursement"},
                {"ko", "BP 지급 架空BP株式会社", "경비 EX-941", "대납 경비"}, {"zh-CN", "BP付款 架空BP株式会社", "经费 EX-941", "代垫费用"}}) {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.forLanguageTag(expected[0]));
            try {
                var labels = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED", null, null, 50).stream()
                        .flatMap(l -> l.getCandidates().stream()).map(c -> c.getLabel()).toList();
                assertThat(labels).contains(expected[1]).anyMatch(label -> label.startsWith(expected[2]))
                        // 経費の種別も同じ言語で出す（#1910）
                        .anyMatch(label -> label.startsWith(expected[2]) && label.contains(" " + expected[3] + " "));
            } finally {
                org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
            }
        }
    }

    @Test
    void 合算振込11件分のBP支払が全て金額不一致候補に出て上限超過時は打ち切りが分かる() {
        // #1663 review: 1件10,000円のBP支払11件を110,000円へ合算振込する想定。
        // 金額不一致候補を10件で打ち切ると11件目が対応づけできない。
        for (int i = 0; i < 11; i++) {
            insertBpPaymentForCandidate(9500L + i, i);
        }
        bankService.importStatement(MAIN_ACCOUNT, csvFile("combined.csv",
                mainRow("2026-10-1", "2026-10-31", "", "", "", "", "", "¥1,000,000"),
                mainRow("2026-10-1", "2026-10-31", "10", "30", "", "¥110,000", "振込　カクウBP", "¥890,000")));

        LineView line = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED", null, null, 50).stream()
                .filter(l -> l.getAmount().compareTo(new BigDecimal("110000")) == 0).findFirst().orElseThrow();
        var bpCandidates = line.getCandidates().stream()
                .filter(c -> "BP_PAYMENT".equals(c.getType())).toList();
        assertThat(bpCandidates).hasSize(11);
        assertThat(bpCandidates).allMatch(c -> !c.isAmountMatch());
        assertThat(bpCandidates.stream().map(c -> c.getTargetId()).toList())
                .containsExactlyInAnyOrder(9500L, 9501L, 9502L, 9503L, 9504L, 9505L,
                        9506L, 9507L, 9508L, 9509L, 9510L);
        assertThat(line.isCandidatesTruncated()).isFalse();

        // 全体上限50件を超えたら50件で打ち切り、続きがあることをDTOで知らせる
        for (int i = 11; i < 51; i++) {
            insertBpPaymentForCandidate(9500L + i, i);
        }
        LineView truncatedLine = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED", null, null, 50).stream()
                .filter(l -> l.getAmount().compareTo(new BigDecimal("110000")) == 0).findFirst().orElseThrow();
        assertThat(truncatedLine.getCandidates()).hasSize(50);
        assertThat(truncatedLine.isCandidatesTruncated()).isTrue();
    }

    private void insertBpPaymentForCandidate(long id, int monthOffset) {
        String workMonth = java.time.YearMonth.of(2020, 1).plusMonths(monthOffset).toString();
        jdbcTemplate.update("INSERT INTO t_work_record (id, contract_id, work_month, actual_hours, billing_amount, payment_amount, status) "
                + "VALUES (?, 9401, ?, 160, 10000, 10000, '確定')", id, workMonth);
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, layer_order, payee_company_name, "
                + "bp_company_name_snapshot, amount, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, status, bank_transfer_fee, deleted_flag, version) "
                + "VALUES (?, ?, 1, '架空BP株式会社', '架空BP株式会社', 10000, 0, 10000, 1, 1, "
                + "'未払', 0, 0, 0)", id, id);
    }

    @Test
    void 口座間振替とCSV取込元の入金消込とfreee選択の遮断() {
        bankService.importStatement(MAIN_ACCOUNT, csvFile("main-sep.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥100,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "", "¥50,000", "振替", "¥50,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "20", "¥30,000", "", "振込　ベツノカイシヤ", "¥80,000")));
        bankService.importStatement(SUB_ACCOUNT, csvFile("sub-sep.csv",
                row("212", "7654322", "2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"),
                row("212", "7654322", "2026-9-1", "2026-9-30", "9", "10", "¥50,000", "", "振替", "¥50,000")));

        Long withdrawalLine = lineId("WITHDRAWAL", "50000", "2026-09-10");
        Long depositLine = jdbcTemplate.queryForObject(
                "SELECT id FROM t_bank_statement_line WHERE bank_account_id = ? AND direction = 'DEPOSIT'",
                Long.class, SUB_ACCOUNT);
        MatchTransferRequest transfer = new MatchTransferRequest();
        transfer.setOtherLineId(depositLine);
        LineView view = bankService.matchTransfer(withdrawalLine, transfer);
        bankService.matchTransfer(withdrawalLine, transfer);
        assertThat(view.getGlEntryId()).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'BANK_STATEMENT_LINE'"))
                .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line WHERE status = 'POSTED'"))
                .isEqualTo(2);

        // CSV取込元の口座は入金消込画面からも取得でき、再取得で増えない
        ReconciliationFetchResultDto fetched = reconciliationService.fetchAndReconcile(
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), MAIN_ACCOUNT);
        assertThat(fetched.getFetchedCount()).isEqualTo(1);
        assertThat(fetched.getNewCount()).isEqualTo(1);
        ReconciliationFetchResultDto fetchedAgain = reconciliationService.fetchAndReconcile(
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30), MAIN_ACCOUNT);
        assertThat(fetchedAgain.getNewCount()).isZero();
        assertThat(count("SELECT COUNT(*) FROM t_bank_deposit WHERE source_type = 'CSV'")).isEqualTo(1);

        // CSV口座がある法人で口座未指定のfreee取得は、同じ入金が2回出ないよう遮断する
        assertThatThrownBy(() -> reconciliationService.fetchAndReconcile(
                LocalDate.of(2026, 9, 1), LocalDate.of(2026, 9, 30)))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 月末取り直し後の翌月取込と規則正規化と二重消込防止() {
        // 1. 9月を取り込み、同じ9月を深夜入金1件追加で取り直した後に10月を取り込めること（指摘3）
        bankService.importStatement(MAIN_ACCOUNT, csvFile("sep-1.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥100,000")));
        bankService.importStatement(MAIN_ACCOUNT, csvFile("sep-2.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥100,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "30", "¥50,000", "", "振込　シヨウジ", "¥150,000")));
        ImportView oct = bankService.importStatement(MAIN_ACCOUNT, csvFile("oct.csv",
                mainRow("2026-10-1", "2026-10-31", "", "", "", "", "", "¥150,000"),
                mainRow("2026-10-1", "2026-10-31", "10", "5", "", "¥10,000", "振替　ｶｰﾄﾞ", "¥140,000"),
                mainRow("2026-10-1", "2026-10-31", "10", "10", "¥20,000", "", "振込　カクウ", "¥160,000")));
        assertThat(oct.getOpeningBalance()).isEqualByComparingTo("150000");

        // 2. カナ混在摘要でも規則が当たること（指摘7）
        RuleSaveRequest rule = new RuleSaveRequest();
        rule.setLegalEntityId(ENTITY_ID);
        rule.setBankAccountId(MAIN_ACCOUNT);
        rule.setDirection("WITHDRAWAL");
        rule.setMatchType("CONTAINS");
        rule.setPattern("カード");
        rule.setAccountCode("6180");
        bankService.saveRule(rule);
        Long cardLineId = lineId("WITHDRAWAL", "10000", "2026-10-05");
        LineView cardLine = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED",
                        LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 5), 10)
                .stream().filter(l -> l.getLineId().equals(cardLineId)).findFirst().orElseThrow();
        assertThat(cardLine.getCandidates()).anyMatch(c -> "RULE".equals(c.getNote()) && "6180".equals(c.getAccountCode()));

        // 3. 入金消込画面に載せたCSV入金を銀行明細画面で科目仕訳にすると未消込から消え、applyは409で止まる（指摘2）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, "
                + "status, subtotal, tax, total, issued_date, due_date, sent_at, invoice_type, deleted_flag) "
                + "VALUES (9410, ?, 9401, 'INV-9410', '2026-09', '送付済', 18182, 1818, 20000, '2026-09-30', '2026-10-31', "
                + "TIMESTAMP '2026-09-30 10:00:00', 'NORMAL', 0)", ENTITY_ID);
        reconciliationService.fetchAndReconcile(
                LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31), MAIN_ACCOUNT);
        Long octDepLine = lineId("DEPOSIT", "20000", "2026-10-10");
        Long depositId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_bank_deposit WHERE statement_line_id = ?", Long.class, octDepLine);
        MatchAccountRequest matchAcct = new MatchAccountRequest();
        matchAcct.setAccountCode("4110");
        bankService.matchAccount(octDepLine, matchAcct);
        assertThat(count("SELECT COUNT(*) FROM t_bank_deposit WHERE id = ?", depositId)).isZero();

        // 強制的に残存した未消込レコードがあっても apply が明細行の FOR UPDATE で409にする
        jdbcTemplate.update("INSERT INTO t_bank_deposit (tenant_id, legal_entity_id, bank_account_id, statement_line_id, "
                + "source_type, deposit_date, amount, payer_name, status) "
                + "VALUES ('default', ?, ?, ?, 'CSV', DATE '2026-10-10', 20000, 'カクウ', '未消込')",
                ENTITY_ID, MAIN_ACCOUNT, octDepLine);
        Long staleDepositId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_bank_deposit WHERE statement_line_id = ?", Long.class, octDepLine);
        assertThatThrownBy(() -> reconciliationService.apply(staleDepositId, 9410L))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.alreadyMatched");
    }

    private void insertSentInvoice(long id, String total) {
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, status, "
                + "subtotal, tax, total, issued_date, due_date, sent_at, invoice_type, deleted_flag) "
                + "VALUES (?, ?, 9401, ?, '2026-08', '送付済', ?, 0, ?, '2026-08-31', '2026-09-30', "
                + "TIMESTAMP '2026-08-31 10:00:00', 'NORMAL', 0)",
                id, ENTITY_ID, "INV-" + id, new BigDecimal(total), new BigDecimal(total));
    }

    private static InvoiceAllocation allocation(long invoiceId, String amount, String fee) {
        InvoiceAllocation a = new InvoiceAllocation();
        a.setInvoiceId(invoiceId);
        a.setAmount(new BigDecimal(amount));
        a.setFee(new BigDecimal(fee));
        return a;
    }

    private static MatchInvoicesRequest split(List<Long> paymentIds, InvoiceAllocation... allocations) {
        MatchInvoicesRequest request = new MatchInvoicesRequest();
        request.setInvoices(List.of(allocations));
        request.setPaymentIds(paymentIds);
        return request;
    }

    /** #1858: 1 つの入金を 2 つの請求書へ分け、片方を取り消しても残った入金と組み直せる。 */
    @Test
    void 一つの入金を複数の請求書へ分けて対応づけ片方を取り消しても組み直せる() {
        insertSentInvoice(9430, "660000");
        insertSentInvoice(9431, "1595000");
        bankService.importStatement(MAIN_ACCOUNT, csvFile("split.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "¥2,254,560", "", "振込　カ）カクウショウジ", "¥2,254,560")));
        Long line = lineId("DEPOSIT", "2254560", "2026-09-10");

        assertSplitRejected(line, split(null, allocation(9430, "660000", "0"), allocation(9431, "1594000", "0")), "splitTotalMismatch");
        assertSplitRejected(line, split(null, allocation(9430, "2254560", "0")), "splitNeedsTwo");
        assertSplitRejected(line, split(null, allocation(9430, "660000", "0"), allocation(9430, "1594560", "0")), "splitDuplicated");
        assertSplitRejected(line, split(null, allocation(9430, "0", "0"), allocation(9431, "2254560", "0")), "splitAmountInvalid");
        assertThat(count("SELECT COUNT(*) FROM t_invoice_payment")).isZero();

        MatchInvoicesRequest request = split(null, allocation(9431, "1594560", "440"), allocation(9430, "660000", "0"));
        LineView posted = bankService.matchInvoices(line, request);
        assertThat(posted.getStatus()).isEqualTo("POSTED");
        assertThat(posted.getLinks()).hasSize(2);
        assertThat(count("SELECT COUNT(*) FROM t_invoice WHERE id IN (9430, 9431) AND status = '入金済'")).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'INVOICE_PAYMENT'")).isEqualTo(2);
        ReconciliationView rec = bankService.reconcile(MAIN_ACCOUNT, LocalDate.of(2026, 9, 30));
        assertThat(rec.isMatched()).isTrue();
        assertThat(rec.getBankOnlyCount()).isZero();
        assertThat(rec.getGlOnlyCount()).isZero();

        // もう一度押しても入金は増えない
        assertSplitRejected(line, request, "alreadyMatched");
        assertThat(count("SELECT COUNT(*) FROM t_invoice_payment")).isEqualTo(2);

        // 片方の入金を取り消すと明細は未処理へ戻り、残った入金は候補に出る
        Long cancelled = jdbcTemplate.queryForObject("SELECT id FROM t_invoice_payment WHERE invoice_id = 9431", Long.class);
        Long kept = jdbcTemplate.queryForObject("SELECT id FROM t_invoice_payment WHERE invoice_id = 9430", Long.class);
        invoiceService.deletePayment(9431L, cancelled, "分け方の誤り");
        LineView back = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED", null, null, 50).get(0);
        assertThat(back.getCandidates()).anySatisfy(c -> {
            assertThat(c.getType()).isEqualTo("INVOICE_PAYMENT");
            assertThat(c.getTargetId()).isEqualTo(kept);
        });
        LineView again = bankService.matchInvoices(line, split(List.of(kept), allocation(9431, "1594560", "440")));
        assertThat(again.getStatus()).isEqualTo("POSTED");
        assertThat(count("SELECT COUNT(*) FROM t_invoice_payment WHERE cancelled_flag = 0")).isEqualTo(2);
    }

    private void assertSplitRejected(Long line, MatchInvoicesRequest request, String key) {
        assertThatThrownBy(() -> bankService.matchInvoices(line, request))
                .isInstanceOf(BusinessException.class).hasMessageContaining(key);
    }

    /** #1856: 上限を超える差は振込手数料として受け付けず、入金だけを登録して残高を残す。 */
    @Test
    void 手数料の上限を超える差は手数料として受け付けない() {
        insertSentInvoice(9432, "500000");
        bankService.importStatement(MAIN_ACCOUNT, csvFile("fee.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "¥200,000", "", "振込　カ）カクウショウジ", "¥200,000")));
        Long line = lineId("DEPOSIT", "200000", "2026-09-10");
        MatchInvoiceRequest request = new MatchInvoiceRequest();
        request.setInvoiceId(9432L);
        request.setFee(new BigDecimal("300000"));
        assertThatThrownBy(() -> bankService.matchInvoice(line, request))
                .isInstanceOf(BusinessException.class).hasMessageContaining("feeOverLimit");
        assertThat(bankService.listAccounts(ENTITY_ID).get(0).getFeeLimit()).isEqualByComparingTo("1000");

        request.setFee(BigDecimal.ZERO);
        bankService.matchInvoice(line, request);
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM t_invoice WHERE id = 9432", String.class))
                .isEqualTo("一部入金");
    }

    /** #1859: 銀行の残高に差がある月は、理由を書くまで締まらず、理由は履歴に残る。 */
    @Test
    void 銀行の残高に差がある月は理由を書いて締めると履歴に残る() {
        bankService.importStatement(MAIN_ACCOUNT, csvFile("diff.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥0"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "¥3,000", "", "ご入金", "¥3,000")));
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month = '2026-09'");
        jdbcTemplate.update("INSERT INTO t_monthly_closing (tenant_id, work_month, confirmed_by, confirmed_at, version) "
                + "VALUES ('default', '2026-09', 1, CURRENT_TIMESTAMP, 0)");
        try {
            assertThat(closingService.getMonthStatus(ENTITY_ID, "2026-09").getBlockers()).singleElement()
                    .satisfies(b -> {
                        assertThat(b.getCode()).isEqualTo("BANK_BALANCE_MISMATCH");
                        assertThat(b.getAmount()).isEqualByComparingTo("3000");
                    });
            // 取込より前の月は比べようがないため止めない
            assertThat(closingService.getMonthStatus(ENTITY_ID, "2026-08").getBlockers())
                    .noneMatch(b -> "BANK_BALANCE_MISMATCH".equals(b.getCode()));
            com.ses.dto.gl.GlClosingDtos.MonthCloseRequest close = new com.ses.dto.gl.GlClosingDtos.MonthCloseRequest();
            close.setLegalEntityId(ENTITY_ID);
            close.setWorkMonth("2026-09");
            close.setReason("月次会計締め");
            assertThatThrownBy(() -> closingService.closeMonth(close))
                    .isInstanceOf(BusinessException.class).hasMessageContaining("bankDiff");

            close.setBankDiffOverrideReason("翌月に対応づけるため");
            assertThat(closingService.closeMonth(close).getBankDiffOverrideReason()).isEqualTo("翌月に対応づけるため");
            assertThat(jdbcTemplate.queryForObject("SELECT reason FROM t_gl_period_event WHERE legal_entity_id = ? "
                    + "AND work_month = '2026-09' AND event_type = 'MONTH_CLOSE'", String.class, ENTITY_ID))
                    .isEqualTo("銀行残高差例外(差額 架空銀行 ¥3,000): 翌月に対応づけるため / 月次会計締め");
        } finally {
            jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month = '2026-09'");
        }
    }

    @Test
    void 対応づけ解除と入金取消とBP未払戻しと仕訳取消で未処理へ戻る() {
        bankService.importStatement(MAIN_ACCOUNT, csvFile("unlink.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥200,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "¥30,000", "", "振込　カクウ", "¥230,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "12", "", "¥50,000", "振込　カクウBP", "¥180,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "15", "", "¥10,000", "手数料", "¥170,000")));

        // 1. 請求書入金 -> deletePayment で明細が UNPROCESSED に戻る（指摘5）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, "
                + "status, subtotal, tax, total, issued_date, due_date, sent_at, invoice_type, deleted_flag) "
                + "VALUES (9420, ?, 9401, 'INV-9420', '2026-08', '送付済', 27273, 2727, 30000, '2026-08-31', '2026-09-30', "
                + "TIMESTAMP '2026-08-31 10:00:00', 'NORMAL', 0)", ENTITY_ID);
        Long depLine = lineId("DEPOSIT", "30000", "2026-09-10");
        MatchInvoiceRequest invReq = new MatchInvoiceRequest();
        invReq.setInvoiceId(9420L);
        bankService.matchInvoice(depLine, invReq);
        Long paymentId = jdbcTemplate.queryForObject(
                "SELECT target_id FROM t_bank_statement_line_link WHERE line_id = ? AND link_type = 'INVOICE_PAYMENT'",
                Long.class, depLine);
        invoiceService.deletePayment(9420L, paymentId, "取消テスト");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_statement_line WHERE id = ?", String.class, depLine)).isEqualTo("UNPROCESSED");
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line_link WHERE line_id = ?", depLine)).isZero();

        // 2. BP支払 -> 未払戻しで明細が UNPROCESSED に戻る（指摘5）
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9421, 9401, 1, '架空BP', 1, 50000, 0.1000, 0, 50000, 1, 1, 0, '未払', 0)");
        Long bpLine = lineId("WITHDRAWAL", "50000", "2026-09-12");
        MatchPaymentsRequest payReq = new MatchPaymentsRequest();
        payReq.setBpPaymentIds(List.of(9421L));
        bankService.matchPayments(bpLine, payReq);
        invoiceService.changeBpPaymentStatus(9421L, "未払", null);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_statement_line WHERE id = ?", String.class, bpLine)).isEqualTo("UNPROCESSED");

        // 3. 科目仕訳 -> unlinkLine で反対仕訳作成＆ UNPROCESSED に戻る（指摘5）
        Long feeLine = lineId("WITHDRAWAL", "10000", "2026-09-15");
        MatchAccountRequest accReq = new MatchAccountRequest();
        accReq.setAccountCode("6180");
        LineView posted = bankService.matchAccount(feeLine, accReq);
        assertThat(posted.getGlEntryId()).isNotNull();
        UnlinkRequest unlinkReq = new UnlinkRequest();
        unlinkReq.setReason("科目誤り");
        LineView reset = bankService.unlinkLine(feeLine, unlinkReq);
        assertThat(reset.getStatus()).isEqualTo("UNPROCESSED");
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE reversed_target_id = ?", posted.getGlEntryId()))
                .isEqualTo(1);
    }

    @Test
    void 手数料込みBPと承認待ち遮断と既存入金仕訳のリンクと照合時点差と未指定口座() {
        // BP候補: 110,000 + 手数料145 = 110,145 の出金候補に出る（指摘6）、審査中承認があれば409（指摘8）
        jdbcTemplate.update("INSERT INTO t_work_record (id, contract_id, work_month, actual_hours, billing_amount, payment_amount, status) "
                + "VALUES (9402, 9401, '2026-08', 160, 800000, 50000, '確定')");
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9430, 9401, 1, '漢字社名パートナー', 1, 100000, 0.1000, 10000, 110000, 1, 1, 0, '未払', 0)");
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9431, 9402, 1, '別社名支払済', 1, 50000, 0.1000, 0, 50000, 1, 1, 0, '支払済', 0)");
        jdbcTemplate.update("UPDATE t_bp_payment SET paid_date = DATE '2026-09-30', paid_bank_account_id = ? WHERE id = 9431",
                MAIN_ACCOUNT);
        // 9/30 付の支払済仕訳を先に作る（10/1の出金とつなぐ用、指摘12）
        Long apId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '2110'", Long.class, ENTITY_ID);
        Long bankGlId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '1120'", Long.class, ENTITY_ID);
        DraftSaveRequest bpPaidEntry = new DraftSaveRequest();
        bpPaidEntry.setLegalEntityId(ENTITY_ID);
        bpPaidEntry.setTransactionDate(LocalDate.of(2026, 9, 30));
        bpPaidEntry.setEntryType("NORMAL");
        bpPaidEntry.setSummary("BP支払 9/30");
        bpPaidEntry.setLines(List.of(
                lineReq("DEBIT", apId, "50000", null, null, null),
                lineReq("CREDIT", bankGlId, "50000", "BANK_ACCOUNT", MAIN_ACCOUNT, "架空銀行")));
        Long bpPaidEntryId = entryService.postDirect(bpPaidEntry).getId();
        jdbcTemplate.update("UPDATE t_gl_entry SET source_type = 'BP_PAYMENT', source_id = 9431, source_event = 'BP_PAYMENT_PAID' "
                + "WHERE id = ?", bpPaidEntryId);

        // 口座未指定の 1120 手入力仕訳（指摘11）
        Long capId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '3110'", Long.class, ENTITY_ID);
        DraftSaveRequest unassignedEntry = new DraftSaveRequest();
        unassignedEntry.setLegalEntityId(ENTITY_ID);
        unassignedEntry.setTransactionDate(LocalDate.of(2026, 9, 1));
        unassignedEntry.setEntryType("NORMAL");
        unassignedEntry.setSummary("口座未指定の開始残高");
        unassignedEntry.setLines(List.of(
                lineReq("DEBIT", bankGlId, "100000", null, null, null),
                lineReq("CREDIT", capId, "100000", null, null, null)));
        entryService.postDirect(unassignedEntry);

        // 既存入金（t_invoice_payment、指摘13）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, "
                + "status, subtotal, tax, total, issued_date, due_date, sent_at, invoice_type, deleted_flag) "
                + "VALUES (9430, ?, 9401, 'INV-9430', '2026-08', '送付済', 27273, 2727, 30000, '2026-08-31', '2026-09-30', "
                + "TIMESTAMP '2026-08-31 10:00:00', 'NORMAL', 0)", ENTITY_ID);
        InvoicePaymentCreateRequest payCreate = new InvoicePaymentCreateRequest();
        payCreate.setPaidDate(LocalDate.of(2026, 9, 15));
        payCreate.setAmount(new BigDecimal("30000"));
        payCreate.setFee(BigDecimal.ZERO);
        payCreate.setBankAccountId(MAIN_ACCOUNT);
        InvoicePaymentResponse existingPay = invoiceService.addPayment(9430L, payCreate);

        bankService.importStatement(MAIN_ACCOUNT, csvFile("mixed.csv",
                mainRow("2026-9-1", "2026-10-31", "", "", "", "", "", "¥200,000"),
                mainRow("2026-9-1", "2026-10-31", "9", "15", "¥30,000", "", "振込　カクウ", "¥230,000"),
                mainRow("2026-9-1", "2026-10-31", "9", "20", "", "¥110,145", "振込　ベツカナ", "¥119,855"),
                mainRow("2026-9-1", "2026-10-31", "10", "1", "", "¥50,000", "振込　ベツカナ", "¥69,855")));

        // 1. 手数料込み出金でも 110,000 の BP が候補に出る（指摘6）
        Long feeInclLine = lineId("WITHDRAWAL", "110145", "2026-09-20");
        LineView feeInclView = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED",
                        LocalDate.of(2026, 9, 20), LocalDate.of(2026, 9, 20), 10)
                .stream().filter(l -> l.getLineId().equals(feeInclLine)).findFirst().orElseThrow();
        assertThat(feeInclView.getCandidates()).anyMatch(c -> "BP_PAYMENT".equals(c.getType()) && Long.valueOf(9430L).equals(c.getTargetId()));

        // 2. 審査中の承認申請がある未払 BP は 409 で拒否される（指摘8）
        jdbcTemplate.update("INSERT INTO t_approval_request (tenant_id, request_type, target_type, target_id, "
                + "target_version, applicant_id, payload_json, route_snapshot_json, status, idempotency_key, deleted_flag) "
                + "VALUES ('default', 'bp_payment.confirm', 'BP_PAYMENT', 9430, 0, 9000, '{}', '{}', 'requested', 'key-9430', 0)");
        MatchPaymentsRequest pendingBpReq = new MatchPaymentsRequest();
        pendingBpReq.setBpPaymentIds(List.of(9430L));
        pendingBpReq.setFeeAmount(new BigDecimal("145"));
        assertThatThrownBy(() -> bankService.matchPayments(feeInclLine, pendingBpReq))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.bpPaymentPendingApproval");

        // 3. 既存入金をリンクだけして二重作成しない（指摘13）
        Long existingPayLine = lineId("DEPOSIT", "30000", "2026-09-15");
        MatchExistingRequest linkPay = new MatchExistingRequest();
        linkPay.setLinkType("INVOICE_PAYMENT");
        linkPay.setTargetId(existingPay.getId());
        bankService.matchExisting(existingPayLine, linkPay);
        assertThat(count("SELECT COUNT(*) FROM t_invoice_payment WHERE invoice_id = 9430 AND cancelled_flag = 0"))
                .isEqualTo(1);

        // 4. 9/30 仕訳を 10/1 出金へつなぐと、基準日 9/30 では会計にだけあるに出る（指摘12）
        Long octBpLine = lineId("WITHDRAWAL", "50000", "2026-10-01");
        MatchPaymentsRequest octBpReq = new MatchPaymentsRequest();
        octBpReq.setBpPaymentIds(List.of(9431L));
        bankService.matchPayments(octBpLine, octBpReq);

        ReconciliationView sep30 = bankService.reconcile(MAIN_ACCOUNT, LocalDate.of(2026, 9, 30));
        assertThat(sep30.getGlOnly()).anyMatch(g -> bpPaidEntryId.equals(g.getEntryId()));
        assertThat(sep30.getUnassignedGlCount()).isGreaterThanOrEqualTo(1);

        ReconciliationView oct01 = bankService.reconcile(MAIN_ACCOUNT, LocalDate.of(2026, 10, 1));
        assertThat(oct01.getGlOnly()).noneMatch(g -> bpPaidEntryId.equals(g.getEntryId()));

        // 5. posting rule の BANK_STATEMENT_FEE / BANK_FEE_REFUND 変更が反映される（指摘10）
        jdbcTemplate.update("INSERT INTO m_gl_posting_rule (tenant_id, legal_entity_id, rule_code, event_type, name, "
                + "debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled) "
                + "VALUES ('default', ?, 'BANK_FEE_REFUND', 'BANK_STATEMENT_LINE', '手数料戻りテスト', '1120', '6200', "
                + "'PUR_RETURN_10', 'TX_DATE', 320, 1)", ENTITY_ID);
        bankService.importStatement(MAIN_ACCOUNT, csvFile("refund.csv",
                mainRow("2026-11-1", "2026-11-30", "", "", "", "", "", "¥69,855"),
                mainRow("2026-11-1", "2026-11-30", "11", "10", "¥45", "", "SMBC ﾌﾘｺﾐﾃｽｳﾘﾖｳﾍﾝｷﾝ202609", "¥69,900")));
        Long refundLine = lineId("DEPOSIT", "45", "2026-11-10");
        LineView refundView = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED",
                        LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 10), 10)
                .stream().filter(l -> l.getLineId().equals(refundLine)).findFirst().orElseThrow();
        assertThat(refundView.getCandidates()).anyMatch(c -> "FEE_REFUND".equals(c.getNote()) && "6200".equals(c.getAccountCode()));
    }

    @Test
    void 既存手動仕訳リンクと保留仕訳の照合と手数料規則の上書き() {
        bankService.importStatement(MAIN_ACCOUNT, csvFile("extra.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥200,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "5", "", "¥12,000", "手入力テスト", "¥188,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "¥30,000", "", "保留仕訳テスト", "¥218,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "15", "", "¥40,145", "振込　テスウリョウ", "¥177,855")));

        // 1. 既存の手動確定仕訳へリンクだけして新規仕訳を増やさない（指摘13）
        Long feeGlId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '6180'", Long.class, ENTITY_ID);
        Long bankGlId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '1120'", Long.class, ENTITY_ID);
        DraftSaveRequest manualReq = new DraftSaveRequest();
        manualReq.setLegalEntityId(ENTITY_ID);
        manualReq.setTransactionDate(LocalDate.of(2026, 9, 5));
        manualReq.setEntryType("NORMAL");
        manualReq.setSummary("手動預金出金テスト");
        manualReq.setLines(List.of(
                lineReq("DEBIT", feeGlId, "12000", null, null, null),
                lineReq("CREDIT", bankGlId, "12000", "BANK_ACCOUNT", MAIN_ACCOUNT, "架空銀行")));
        Long manualEntryId = entryService.postDirect(manualReq).getId();
        long entryCountBefore = count("SELECT COUNT(*) FROM t_gl_entry");

        Long manualLineId = lineId("WITHDRAWAL", "12000", "2026-09-05");
        LineView manualLineView = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED",
                        LocalDate.of(2026, 9, 5), LocalDate.of(2026, 9, 5), 10)
                .stream().filter(l -> l.getLineId().equals(manualLineId)).findFirst().orElseThrow();
        assertThat(manualLineView.getCandidates())
                .anyMatch(c -> "GL_ENTRY".equals(c.getType()) && manualEntryId.equals(c.getTargetId()));

        MatchExistingRequest linkEntryReq = new MatchExistingRequest();
        linkEntryReq.setLinkType("GL_ENTRY");
        linkEntryReq.setTargetId(manualEntryId);
        bankService.matchExisting(manualLineId, linkEntryReq);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry")).isEqualTo(entryCountBefore);

        ReconciliationView sep05 = bankService.reconcile(MAIN_ACCOUNT, LocalDate.of(2026, 9, 5));
        assertThat(sep05.getBankOnly()).noneMatch(l -> manualLineId.equals(l.getLineId()));
        assertThat(sep05.getGlOnly()).noneMatch(g -> manualEntryId.equals(g.getEntryId()));

        // 2. POSTED でも有効な仕訳が基準日時点で存在しない明細（保留・未作成）は「銀行にだけある」に出る（指摘12 例2）
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, "
                + "status, subtotal, tax, total, issued_date, due_date, sent_at, invoice_type, deleted_flag) "
                + "VALUES (9440, ?, 9401, 'INV-9440', '2026-08', '送付済', 27273, 2727, 30000, '2026-08-31', '2026-09-30', "
                + "TIMESTAMP '2026-08-31 10:00:00', 'NORMAL', 0)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_invoice_payment (id, invoice_id, paid_date, amount, fee, bank_account_id, "
                + "remarks, cancelled_flag) VALUES (9440, 9440, DATE '2026-09-10', 30000, 0, ?, '保留シミュレーション', 0)",
                MAIN_ACCOUNT);
        Long pendingInvLineId = lineId("DEPOSIT", "30000", "2026-09-10");
        MatchExistingRequest pendingLinkReq = new MatchExistingRequest();
        pendingLinkReq.setLinkType("INVOICE_PAYMENT");
        pendingLinkReq.setTargetId(9440L);
        bankService.matchExisting(pendingInvLineId, pendingLinkReq);
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'INVOICE_PAYMENT'")).isZero();

        ReconciliationView sep10 = bankService.reconcile(MAIN_ACCOUNT, LocalDate.of(2026, 9, 10));
        assertThat(sep10.getBankOnly()).anyMatch(l -> pendingInvLineId.equals(l.getLineId()));

        // 3. BANK_STATEMENT_FEE の仕訳規則上書きが postFeeEntry の仕訳科目へ反映される（指摘10）
        jdbcTemplate.update("INSERT INTO m_gl_posting_rule (tenant_id, legal_entity_id, rule_code, event_type, name, "
                + "debit_account_code, credit_account_code, tax_code, date_basis, sort_order, enabled) "
                + "VALUES ('default', ?, 'BANK_STATEMENT_FEE', 'BANK_STATEMENT_LINE', '手数料規則テスト', '6200', '1120', "
                + "'PUR_10_INV', 'TX_DATE', 310, 1)", ENTITY_ID);
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9441, 9401, 1, '手数料上書きBP', 1, 40000, 0.1000, 0, 40000, 1, 1, 0, '支払済', 0)");
        jdbcTemplate.update("UPDATE t_bp_payment SET paid_date = DATE '2026-09-15', paid_bank_account_id = ? WHERE id = 9441",
                MAIN_ACCOUNT);
        Long feeOverrideLineId = lineId("WITHDRAWAL", "40145", "2026-09-15");
        MatchPaymentsRequest feePayReq = new MatchPaymentsRequest();
        feePayReq.setBpPaymentIds(List.of(9441L));
        feePayReq.setFeeAmount(new BigDecimal("145"));
        LineView postedFeeLine = bankService.matchPayments(feeOverrideLineId, feePayReq);
        assertThat(postedFeeLine.getGlEntryId()).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM t_gl_line WHERE entry_id = ? AND side = 'DEBIT' AND account_code = '6200'",
                postedFeeLine.getGlEntryId())).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM t_gl_line WHERE entry_id = ? AND side = 'DEBIT' AND account_code = '6180'",
                postedFeeLine.getGlEntryId())).isZero();
    }

    @Test
    void この明細から作った入金とBPと経費は解除を409で拒否し既存リンクと手数料仕訳だけ解除できる() {
        bankService.importStatement(MAIN_ACCOUNT, csvFile("unlink-guard.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥500,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "5", "¥30,000", "", "入金テスト", "¥530,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "8", "", "¥50,000", "BP未払テスト", "¥480,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "", "¥22,000", "経費テスト", "¥458,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "12", "", "¥40,145", "支払済BP手数料", "¥417,855"),
                mainRow("2026-9-1", "2026-9-30", "9", "15", "¥15,000", "", "既存入金リンク", "¥432,855")));
        UnlinkRequest unlinkReq = new UnlinkRequest();
        unlinkReq.setReason("誤選択テスト");

        // 1. matchInvoice で作成した入金は解除を 409 で拒み、t_bank_deposit も消込済のまま維持する
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, "
                + "status, subtotal, tax, total, issued_date, due_date, sent_at, invoice_type, deleted_flag) "
                + "VALUES (9450, ?, 9401, 'INV-9450', '2026-08', '送付済', 27273, 2727, 30000, '2026-08-31', '2026-09-30', "
                + "TIMESTAMP '2026-08-31 10:00:00', 'NORMAL', 0)", ENTITY_ID);
        Long depLine = lineId("DEPOSIT", "30000", "2026-09-05");
        MatchInvoiceRequest invReq = new MatchInvoiceRequest();
        invReq.setInvoiceId(9450L);
        bankService.matchInvoice(depLine, invReq);
        assertThatThrownBy(() -> bankService.unlinkLine(depLine, unlinkReq))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.unlinkRequiresPaymentCancel");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_statement_line WHERE id = ?", String.class, depLine)).isEqualTo("POSTED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_deposit WHERE statement_line_id = ?", String.class, depLine)).isEqualTo("消込済");
        Long createdPaymentId = jdbcTemplate.queryForObject(
                "SELECT target_id FROM t_bank_statement_line_link WHERE line_id = ? AND link_type = 'INVOICE_PAYMENT'",
                Long.class, depLine);
        invoiceService.deletePayment(9450L, createdPaymentId, "入金取消");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_statement_line WHERE id = ?", String.class, depLine)).isEqualTo("UNPROCESSED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_deposit WHERE statement_line_id = ?", String.class, depLine)).isEqualTo("未消込");

        // 2. matchPayments で支払済にした未払BPは解除を 409 で拒み、未払戻しで UNPROCESSED へ戻る
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9450, 9401, 1, '未払BP', 1, 50000, 0.1000, 0, 50000, 1, 1, 0, '未払', 0)");
        Long bpLine = lineId("WITHDRAWAL", "50000", "2026-09-08");
        MatchPaymentsRequest bpReq = new MatchPaymentsRequest();
        bpReq.setBpPaymentIds(List.of(9450L));
        bankService.matchPayments(bpLine, bpReq);
        assertThatThrownBy(() -> bankService.unlinkLine(bpLine, unlinkReq))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.unlinkRequiresBpRevert");
        invoiceService.changeBpPaymentStatus(9450L, "未払", null);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_statement_line WHERE id = ?", String.class, bpLine)).isEqualTo("UNPROCESSED");

        // 3. matchPayments で支払済にした経費は解除を 409 で拒み、EXPENSE_PAID 仕訳取消で UNPROCESSED へ戻る
        jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, "
                + "amount, status, deleted_flag, version) "
                + "VALUES (9451, 9401, 'EX-9451', '2026-09-01', '立替経費', 22000, '会計連携済', 0, 0)");
        Long exLine = lineId("WITHDRAWAL", "22000", "2026-09-10");
        MatchPaymentsRequest exReq = new MatchPaymentsRequest();
        exReq.setExpenseIds(List.of(9451L));
        bankService.matchPayments(exLine, exReq);
        assertThatThrownBy(() -> bankService.unlinkLine(exLine, unlinkReq))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.unlinkRequiresExpenseAdjustment");
        Long exPaidEntryId = jdbcTemplate.queryForObject(
                "SELECT id FROM t_gl_entry WHERE source_type = 'EXPENSE_REQUEST' AND source_id = 9451 "
                        + "AND source_event = 'EXPENSE_PAID'", Long.class);
        entryService.reverseAutoEntry("default", ENTITY_ID, exPaidEntryId,
                GlAutoPostingService.SRC_EXPENSE_REQUEST, 9451L,
                GlAutoPostingService.EVT_EXPENSE_PAID_CANCELLED,
                LocalDate.of(2026, 9, 10), "経費支払仕訳取消テスト", 9000L, "管理者テスト");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_statement_line WHERE id = ?", String.class, exLine)).isEqualTo("UNPROCESSED");

        // 4. 支払済BP＋残余手数料（created_by_statement = 0 + 手数料 BANK_STATEMENT_LINE）は解除でき、手数料仕訳だけ取り消される
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9452, 9401, 1, '支払済BP', 2, 40000, 0.1000, 0, 40000, 1, 1, 0, '支払済', 0)");
        jdbcTemplate.update("UPDATE t_bp_payment SET paid_date = DATE '2026-09-12', paid_bank_account_id = ? WHERE id = 9452",
                MAIN_ACCOUNT);
        Long paidBpFeeLine = lineId("WITHDRAWAL", "40145", "2026-09-12");
        MatchPaymentsRequest paidBpFeeReq = new MatchPaymentsRequest();
        paidBpFeeReq.setBpPaymentIds(List.of(9452L));
        paidBpFeeReq.setFeeAmount(new BigDecimal("145"));
        LineView paidBpFeeView = bankService.matchPayments(paidBpFeeLine, paidBpFeeReq);
        assertThat(paidBpFeeView.getGlEntryId()).isNotNull();
        LineView unlinkedPaidBp = bankService.unlinkLine(paidBpFeeLine, unlinkReq);
        assertThat(unlinkedPaidBp.getStatus()).isEqualTo("UNPROCESSED");
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE reversed_target_id = ?", paidBpFeeView.getGlEntryId()))
                .isEqualTo(1);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bp_payment WHERE id = 9452", String.class)).isEqualTo("支払済");

        // 5. matchExisting（既存 t_invoice_payment、created_by_statement = 0）は解除でき、既存入金は残る
        jdbcTemplate.update("INSERT INTO t_invoice (id, legal_entity_id, customer_id, invoice_no, billing_month, "
                + "status, subtotal, tax, total, issued_date, due_date, sent_at, invoice_type, deleted_flag) "
                + "VALUES (9453, ?, 9401, 'INV-9453', '2026-08', '送付済', 13636, 1364, 15000, '2026-08-31', '2026-09-30', "
                + "TIMESTAMP '2026-08-31 10:00:00', 'NORMAL', 0)", ENTITY_ID);
        InvoicePaymentCreateRequest existPayCreate = new InvoicePaymentCreateRequest();
        existPayCreate.setPaidDate(LocalDate.of(2026, 9, 15));
        existPayCreate.setAmount(new BigDecimal("15000"));
        existPayCreate.setFee(BigDecimal.ZERO);
        existPayCreate.setBankAccountId(MAIN_ACCOUNT);
        InvoicePaymentResponse existPay = invoiceService.addPayment(9453L, existPayCreate);
        Long existPayLine = lineId("DEPOSIT", "15000", "2026-09-15");
        MatchExistingRequest existPayReq = new MatchExistingRequest();
        existPayReq.setLinkType("INVOICE_PAYMENT");
        existPayReq.setTargetId(existPay.getId());
        bankService.matchExisting(existPayLine, existPayReq);
        LineView unlinkedExistPay = bankService.unlinkLine(existPayLine, unlinkReq);
        assertThat(unlinkedExistPay.getStatus()).isEqualTo("UNPROCESSED");
        assertThat(count("SELECT COUNT(*) FROM t_invoice_payment WHERE id = ? AND cancelled_flag = 0",
                existPay.getId())).isEqualTo(1);
    }

    @Test
    void BPと経費の自動仕訳をGL_ENTRYでつないでも正規種別に保存し二重リンクを409で防ぐ() {
        Long apId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '2110'", Long.class, ENTITY_ID);
        Long apOtherId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '2120'", Long.class, ENTITY_ID);
        Long bankGlId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '1120'", Long.class, ENTITY_ID);

        bankService.importStatement(MAIN_ACCOUNT, csvFile("canonical-link.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥600,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "5", "", "¥110,000", "BP重複1", "¥490,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "6", "", "¥110,000", "BP重複2", "¥380,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "8", "", "¥18,000", "経費重複1", "¥362,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "9", "", "¥18,000", "経費重複2", "¥344,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "12", "", "¥33,000", "防御BP1", "¥311,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "13", "", "¥33,000", "防御BP2", "¥278,000")));

        // 1. 支払済BP 9460 の自動仕訳
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9460, 9401, 1, '重複検査BP', 1, 100000, 0.1000, 10000, 110000, 1, 1, 0, '支払済', 0)");
        jdbcTemplate.update("UPDATE t_bp_payment SET paid_date = DATE '2026-09-05', paid_bank_account_id = ? WHERE id = 9460",
                MAIN_ACCOUNT);
        DraftSaveRequest bpDraft = new DraftSaveRequest();
        bpDraft.setLegalEntityId(ENTITY_ID);
        bpDraft.setTransactionDate(LocalDate.of(2026, 9, 5));
        bpDraft.setEntryType("NORMAL");
        bpDraft.setSummary("BP支払 9460");
        bpDraft.setLines(List.of(
                lineReq("DEBIT", apId, "110000", null, null, null),
                lineReq("CREDIT", bankGlId, "110000", "BANK_ACCOUNT", MAIN_ACCOUNT, "架空銀行")));
        Long bpEntryId = entryService.postDirect(bpDraft).getId();
        jdbcTemplate.update("UPDATE t_gl_entry SET source_type = 'BP_PAYMENT', source_id = 9460, source_event = 'BP_PAYMENT_PAID' "
                + "WHERE id = ?", bpEntryId);

        Long bpLine1 = lineId("WITHDRAWAL", "110000", "2026-09-05");
        Long bpLine2 = lineId("WITHDRAWAL", "110000", "2026-09-06");
        LineView bpView1 = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED",
                        LocalDate.of(2026, 9, 5), LocalDate.of(2026, 9, 5), 10)
                .stream().filter(l -> l.getLineId().equals(bpLine1)).findFirst().orElseThrow();
        assertThat(bpView1.getCandidates()).anyMatch(c -> "BP_PAYMENT".equals(c.getType()) && Long.valueOf(9460L).equals(c.getTargetId()));
        assertThat(bpView1.getCandidates()).noneMatch(c -> "GL_ENTRY".equals(c.getType()) && bpEntryId.equals(c.getTargetId()));

        MatchExistingRequest linkBpEntry = new MatchExistingRequest();
        linkBpEntry.setLinkType("GL_ENTRY");
        linkBpEntry.setTargetId(bpEntryId);
        bankService.matchExisting(bpLine1, linkBpEntry);
        // 同じ明細への再送は冪等
        bankService.matchExisting(bpLine1, linkBpEntry);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT link_type FROM t_bank_statement_line_link WHERE line_id = ?", String.class, bpLine1))
                .isEqualTo("BP_PAYMENT");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT target_id FROM t_bank_statement_line_link WHERE line_id = ?", Long.class, bpLine1))
                .isEqualTo(9460L);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT created_by_statement FROM t_bank_statement_line_link WHERE line_id = ?", Integer.class, bpLine1))
                .isZero();

        LineView bpView2 = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED",
                        LocalDate.of(2026, 9, 6), LocalDate.of(2026, 9, 6), 10)
                .stream().filter(l -> l.getLineId().equals(bpLine2)).findFirst().orElseThrow();
        assertThat(bpView2.getCandidates()).noneMatch(c -> "BP_PAYMENT".equals(c.getType()) && Long.valueOf(9460L).equals(c.getTargetId()));
        assertThat(bpView2.getCandidates()).noneMatch(c -> "GL_ENTRY".equals(c.getType()) && bpEntryId.equals(c.getTargetId()));

        MatchPaymentsRequest dupBpPay = new MatchPaymentsRequest();
        dupBpPay.setBpPaymentIds(List.of(9460L));
        assertThatThrownBy(() -> bankService.matchPayments(bpLine2, dupBpPay))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.targetAlreadyLinked");
        assertThatThrownBy(() -> bankService.matchExisting(bpLine2, linkBpEntry))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.targetAlreadyLinked");

        // 2. 支払済経費 9461 の自動仕訳も EXPENSE_REQUEST へ正規化され、別明細への二重リンクを 409 で防ぐ
        jdbcTemplate.update("INSERT INTO t_expense_request (id, engineer_id, expense_no, expense_date, category, "
                + "amount, status, deleted_flag, version) "
                + "VALUES (9461, 9401, 'EX-9461', '2026-09-01', '立替経費', 18000, '支払済', 0, 0)");
        jdbcTemplate.update("UPDATE t_expense_request SET paid_date = DATE '2026-09-08', paid_bank_account_id = ? WHERE id = 9461",
                MAIN_ACCOUNT);
        DraftSaveRequest exDraft = new DraftSaveRequest();
        exDraft.setLegalEntityId(ENTITY_ID);
        exDraft.setTransactionDate(LocalDate.of(2026, 9, 8));
        exDraft.setEntryType("NORMAL");
        exDraft.setSummary("経費支払 9461");
        exDraft.setLines(List.of(
                lineReq("DEBIT", apOtherId, "18000", null, null, null),
                lineReq("CREDIT", bankGlId, "18000", "BANK_ACCOUNT", MAIN_ACCOUNT, "架空銀行")));
        Long exEntryId = entryService.postDirect(exDraft).getId();
        jdbcTemplate.update("UPDATE t_gl_entry SET source_type = 'EXPENSE_REQUEST', source_id = 9461, source_event = 'EXPENSE_PAID' "
                + "WHERE id = ?", exEntryId);

        Long exLine1 = lineId("WITHDRAWAL", "18000", "2026-09-08");
        Long exLine2 = lineId("WITHDRAWAL", "18000", "2026-09-09");
        LineView exView1 = bankService.listLines(MAIN_ACCOUNT, "UNPROCESSED",
                        LocalDate.of(2026, 9, 8), LocalDate.of(2026, 9, 8), 10)
                .stream().filter(l -> l.getLineId().equals(exLine1)).findFirst().orElseThrow();
        assertThat(exView1.getCandidates()).anyMatch(c -> "EXPENSE_REQUEST".equals(c.getType()) && Long.valueOf(9461L).equals(c.getTargetId()));
        assertThat(exView1.getCandidates()).noneMatch(c -> "GL_ENTRY".equals(c.getType()) && exEntryId.equals(c.getTargetId()));

        MatchExistingRequest linkExEntry = new MatchExistingRequest();
        linkExEntry.setLinkType("GL_ENTRY");
        linkExEntry.setTargetId(exEntryId);
        bankService.matchExisting(exLine1, linkExEntry);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT link_type FROM t_bank_statement_line_link WHERE line_id = ?", String.class, exLine1))
                .isEqualTo("EXPENSE_REQUEST");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT target_id FROM t_bank_statement_line_link WHERE line_id = ?", Long.class, exLine1))
                .isEqualTo(9461L);

        MatchPaymentsRequest dupExPay = new MatchPaymentsRequest();
        dupExPay.setExpenseIds(List.of(9461L));
        assertThatThrownBy(() -> bankService.matchPayments(exLine2, dupExPay))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.targetAlreadyLinked");
        assertThatThrownBy(() -> bankService.matchExisting(exLine2, linkExEntry))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.targetAlreadyLinked");

        // 3. 防御検査: 既存GL_ENTRYリンク（旧状態再現）が別明細に残っていても matchPayments が 409 で止める
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9462, 9401, 1, '防御BP', 2, 30000, 0.1000, 3000, 33000, 1, 1, 0, '支払済', 0)");
        jdbcTemplate.update("UPDATE t_bp_payment SET paid_date = DATE '2026-09-12', paid_bank_account_id = ? WHERE id = 9462",
                MAIN_ACCOUNT);
        DraftSaveRequest defBpDraft = new DraftSaveRequest();
        defBpDraft.setLegalEntityId(ENTITY_ID);
        defBpDraft.setTransactionDate(LocalDate.of(2026, 9, 12));
        defBpDraft.setEntryType("NORMAL");
        defBpDraft.setSummary("BP支払 9462");
        defBpDraft.setLines(List.of(
                lineReq("DEBIT", apId, "33000", null, null, null),
                lineReq("CREDIT", bankGlId, "33000", "BANK_ACCOUNT", MAIN_ACCOUNT, "架空銀行")));
        Long defBpEntryId = entryService.postDirect(defBpDraft).getId();
        jdbcTemplate.update("UPDATE t_gl_entry SET source_type = 'BP_PAYMENT', source_id = 9462, source_event = 'BP_PAYMENT_PAID' "
                + "WHERE id = ?", defBpEntryId);
        Long defBpLine1 = lineId("WITHDRAWAL", "33000", "2026-09-12");
        Long defBpLine2 = lineId("WITHDRAWAL", "33000", "2026-09-13");
        jdbcTemplate.update("INSERT INTO t_bank_statement_line_link (tenant_id, legal_entity_id, line_id, link_type, "
                + "target_id, amount, fee_amount, gl_entry_id, created_by_statement) "
                + "VALUES ('default', ?, ?, 'GL_ENTRY', ?, 33000, 0, ?, 0)",
                ENTITY_ID, defBpLine1, defBpEntryId, defBpEntryId);
        MatchPaymentsRequest defBpPay = new MatchPaymentsRequest();
        defBpPay.setBpPaymentIds(List.of(9462L));
        assertThatThrownBy(() -> bankService.matchPayments(defBpLine2, defBpPay))
                .isInstanceOf(BusinessException.class)
                .hasMessage("error.gl.bank.targetAlreadyLinked");
    }

    @Test
    void 支払済BPと手数料仕訳を対応づけた後にBPを未払へ戻すと手数料仕訳も取り消され再対応づけで二重計上しない() {
        Long apId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '2110'", Long.class, ENTITY_ID);
        Long bankGlId = jdbcTemplate.queryForObject(
                "SELECT id FROM m_gl_account WHERE legal_entity_id = ? AND code = '1120'", Long.class, ENTITY_ID);

        // 1. 支払済BP 9470（税込 40,000円・手数料0円）とその自動仕訳を用意
        jdbcTemplate.update("INSERT INTO t_bp_payment (id, work_record_id, bp_company_id, bp_company_name_snapshot, "
                + "layer_order, amount, tax_rate, tax_amount, tax_inclusive_amount, tax_confirmed_flag, "
                + "company_bears_payment_flag, bank_transfer_fee, status, deleted_flag) "
                + "VALUES (9470, 9401, 1, '手数料二重防止BP', 1, 40000, 0.1000, 0, 40000, 1, 1, 0, '支払済', 0)");
        jdbcTemplate.update("UPDATE t_bp_payment SET paid_date = DATE '2026-09-10', paid_bank_account_id = ? WHERE id = 9470",
                MAIN_ACCOUNT);
        DraftSaveRequest bpPaidDraft = new DraftSaveRequest();
        bpPaidDraft.setLegalEntityId(ENTITY_ID);
        bpPaidDraft.setTransactionDate(LocalDate.of(2026, 9, 10));
        bpPaidDraft.setEntryType("NORMAL");
        bpPaidDraft.setSummary("BP支払 9470");
        bpPaidDraft.setLines(List.of(
                lineReq("DEBIT", apId, "40000", null, null, null),
                lineReq("CREDIT", bankGlId, "40000", "BANK_ACCOUNT", MAIN_ACCOUNT, "架空銀行")));
        Long bpPaidEntryId = entryService.postDirect(bpPaidDraft).getId();
        jdbcTemplate.update("UPDATE t_gl_entry SET source_type = 'BP_PAYMENT', source_id = 9470, source_event = 'BP_PAYMENT_PAID' "
                + "WHERE id = ?", bpPaidEntryId);

        // 2. 出金 40,145円 を取り込み、手数料 145円 で対応づけ（FEE:<lineId> 仕訳が作られる）
        bankService.importStatement(MAIN_ACCOUNT, csvFile("bp-fee-revert.csv",
                mainRow("2026-9-1", "2026-9-30", "", "", "", "", "", "¥200,000"),
                mainRow("2026-9-1", "2026-9-30", "9", "10", "", "¥40,145", "振込　テスウリョウ", "¥159,855")));
        Long line = lineId("WITHDRAWAL", "40145", "2026-09-10");
        MatchPaymentsRequest req = new MatchPaymentsRequest();
        req.setBpPaymentIds(List.of(9470L));
        req.setFeeAmount(new BigDecimal("145"));
        LineView matched = bankService.matchPayments(line, req);
        Long feeEntryId = matched.getGlEntryId();
        assertThat(feeEntryId).isNotNull();
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE source_type = 'BANK_STATEMENT_LINE' AND id = ?",
                feeEntryId)).isEqualTo(1);

        // 3. BP 9470 を未払へ戻すと、明細は未処理へ戻り、145円の手数料仕訳にも反対仕訳が作られる
        invoiceService.changeBpPaymentStatus(9470L, "未払", null);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bank_statement_line WHERE id = ?", String.class, line)).isEqualTo("UNPROCESSED");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT gl_entry_id FROM t_bank_statement_line WHERE id = ?", Long.class, line)).isNull();
        assertThat(count("SELECT COUNT(*) FROM t_bank_statement_line_link WHERE line_id = ?", line)).isZero();
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry WHERE reversed_target_id = ?", feeEntryId)).isEqualTo(1);

        // 4. 未払に戻った BP 9470 を同じ出金 40,145円（手数料145円）で対応づけ直す
        LineView rematched = bankService.matchPayments(line, req);
        assertThat(rematched.getStatus()).isEqualTo("POSTED");
        assertThat(rematched.getGlEntryId()).isNull();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT status FROM t_bp_payment WHERE id = 9470", String.class)).isEqualTo("支払済");
        assertThat(jdbcTemplate.queryForObject(
                "SELECT bank_transfer_fee FROM t_bp_payment WHERE id = 9470", BigDecimal.class))
                .isEqualByComparingTo("145");
        assertThat(count("SELECT COUNT(*) FROM t_gl_entry e WHERE e.source_type = 'BP_PAYMENT' AND e.source_id = 9470 "
                + "AND e.source_event = 'BP_PAYMENT_PAID' AND e.entry_type <> 'REVERSAL' "
                + "AND NOT EXISTS (SELECT 1 FROM t_gl_entry r WHERE r.reversed_target_id = e.id)")).isEqualTo(1);

        // 5. 基準日残高照合で手数料が二重計上されず -40,145 になり、取消済み手数料仕訳は glOnly に出ない
        ReconciliationView rec = bankService.reconcile(MAIN_ACCOUNT, LocalDate.of(2026, 9, 10));
        assertThat(rec.getGlBalance()).isEqualByComparingTo("-40145");
        assertThat(rec.getGlOnly()).noneMatch(g -> feeEntryId.equals(g.getEntryId()));
    }

    private static LineRequest lineReq(String side, Long accountId, String amount,
                                       String subledgerType, Long subledgerId, String subledgerName) {
        LineRequest lr = new LineRequest();
        lr.setSide(side);
        lr.setAccountId(accountId);
        lr.setAmount(new BigDecimal(amount));
        lr.setSubledgerType(subledgerType);
        lr.setSubledgerId(subledgerId);
        lr.setSubledgerName(subledgerName);
        return lr;
    }

    private void loginAdmin() {
        SysUser user = new SysUser();
        user.setId(9000L);
        user.setUsername("gl-bank-admin");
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
