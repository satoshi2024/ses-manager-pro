package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlComparisonDtos.ComparisonView;
import com.ses.dto.gl.GlComparisonDtos.MappingSaveRequest;
import com.ses.dto.gl.GlComparisonDtos.ReasonSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.entity.SysUser;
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

import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * freee との月次比較（#1574 比較部分）の H2 結合試験。架空の数字だけを使う。
 * 受入れ基準（比較部分）: 4数字が並び差0で自動「差なし」/ 自社仕訳を変えると差が出て
 * 原因の仕訳へ移れる / 集計途中で差なしとしない / 一致後の数値変化で「もう一度確認」/
 * 対応なし科目で比較が終わらない。
 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class GlFreeeComparisonH2IntegrationTest {

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlFreeeComparisonService comparisonService;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final Long ENTITY_A = 9201L;
    private static final Long ENTITY_B = 9202L;
    private static final String MONTH = "2026-08";

    private Map<String, AccountView> accounts;

    @BeforeEach
    void setUp() {
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-CMP-A', 'テスト法人A', '事業部', '2020-01-01', '有効', 0)", ENTITY_A);
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-CMP-B', 'テスト法人B', '事業部', '2020-01-01', '有効', 0)", ENTITY_B);
        loginAs(9100L, "管理者");

        SettingSaveRequest setting = new SettingSaveRequest();
        setting.setLegalEntityId(ENTITY_A);
        setting.setEffectiveFrom(LocalDate.of(2026, 4, 1));
        setting.setBookkeepingStartDate(LocalDate.of(2026, 4, 1));
        setting.setTaxPayerType("TAXABLE");
        setting.setTaxAccountingMethod("EXCLUSIVE");
        setting.setTaxCalculationMethod("GENERAL");
        setting.setTaxRoundingMode("DOWN");
        setting.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(setting);

        PeriodSaveRequest period = new PeriodSaveRequest();
        period.setLegalEntityId(ENTITY_A);
        period.setPeriodNumber(1);
        period.setName("第1期");
        period.setStartDate(LocalDate.of(2026, 4, 1));
        period.setEndDate(LocalDate.of(2027, 3, 31));
        foundationService.createPeriod(period);
        foundationService.initializeDefaultAccounts(ENTITY_A);
        accounts = foundationService.listAccounts(ENTITY_A, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));

        // 7月: 資本金払込（8月の期首残高になる）
        post(LocalDate.of(2026, 7, 15), "資本金払込",
                line("DEBIT", "1120", "1000000"), line("CREDIT", "3110", "1000000"));
        // 8月: 売上入金
        post(LocalDate.of(2026, 8, 10), "売上入金",
                line("DEBIT", "1120", "110000"),
                line("CREDIT", "4110", "100000"),
                line("CREDIT", "2180", "10000"));

        saveMapping(101L, "普通預金", "1120");
        saveMapping(201L, "資本金", "3110");
        saveMapping(401L, "仮受消費税等", "2180");
        saveMapping(301L, "売上高", "4110");
    }

    @AfterEach
    void clearAuth() {
        SecurityContextHolder.clearContext();
    }

    private String trialCsv(String salesCredit) {
        return """
                区分,勘定科目ID,勘定科目名,期首残高,借方金額,貸方金額,期末残高
                BS,101,普通預金,1000000,110000,0,1110000
                BS,201,資本金,1000000,0,0,1000000
                BS,401,仮受消費税等,0,0,10000,10000
                PL,301,売上高,0,0,%s,%s
                """.formatted(salesCredit, salesCredit);
    }

    private ComparisonView importTrial(String csv) {
        return comparisonService.importTrialFromCsv(ENTITY_A, MONTH,
                new ByteArrayInputStream(csv.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void 差0の月は自動で差なしになり一致を記録でき数値変化でもう一度確認に戻る() {
        ComparisonView view = importTrial(trialCsv("100000"));

        assertThat(view.getStatus()).isEqualTo("NO_DIFF");
        assertThat(view.getUnexplainedDiffCount()).isZero();
        assertThat(view.isCanAgree()).isTrue();
        assertThat(view.getSnapshotFetchedAt()).isNotNull();
        // 全部の科目に4数字が並ぶ
        assertThat(view.getRows()).hasSize(accounts.size());
        var bank = view.getRows().stream()
                .filter(r -> "1120".equals(r.getGlAccountCode())).findFirst().orElseThrow();
        assertThat(bank.getLocal().getOpening()).isEqualByComparingTo("1000000");
        assertThat(bank.getLocal().getDebit()).isEqualByComparingTo("110000");
        assertThat(bank.getLocal().getClosing()).isEqualByComparingTo("1110000");
        assertThat(bank.getFreee().getClosing()).isEqualByComparingTo("1110000");
        assertThat(bank.getDiff().getClosing()).isEqualByComparingTo("0");

        ComparisonView agreed = comparisonService.agree(ENTITY_A, MONTH);
        assertThat(agreed.getStatus()).isEqualTo("AGREED");
        assertThat(agreed.getAgreedAt()).isNotNull();

        // 一致記録の後に自社側の数字が変わると「もう一度確認」に戻る
        post(LocalDate.of(2026, 8, 20), "追加売上",
                line("DEBIT", "1120", "5000"), line("CREDIT", "4110", "5000"));
        ComparisonView recheck = comparisonService.getComparison(ENTITY_A, MONTH);
        assertThat(recheck.getStatus()).isEqualTo("RECHECK");
        // 差行から両仕訳一覧へ移れる
        var sales = recheck.getRows().stream()
                .filter(r -> "4110".equals(r.getGlAccountCode())).findFirst().orElseThrow();
        assertThat(sales.isHasDiff()).isTrue();
        assertThat(sales.getLocalJournalPath()).contains("accountId=" + accounts.get("4110").getId())
                .contains("dateFrom=2026-08-01").contains("dateTo=2026-08-31");
        assertThat(sales.getFreeeJournalPath()).contains("#journal");
    }

    @Test
    void 試算表CSVはBSとPLを別ファイルで取り込める() {
        String bsCsv = """
                区分,勘定科目ID,勘定科目名,期首残高,借方金額,貸方金額,期末残高
                BS,101,普通預金,1000000,110000,0,1110000
                BS,201,資本金,1000000,0,0,1000000
                BS,401,仮受消費税等,0,0,10000,10000
                """;
        ComparisonView bsOnly = importTrial(bsCsv);
        // PL未取込の間は売上高に差が出る
        assertThat(bsOnly.getStatus()).isEqualTo("DIFF");

        String plCsv = """
                区分,勘定科目ID,勘定科目名,期首残高,借方金額,貸方金額,期末残高
                PL,301,売上高,0,0,100000,100000
                """;
        ComparisonView both = importTrial(plCsv);
        assertThat(both.getStatus()).isEqualTo("NO_DIFF");
        assertThat(both.isCanAgree()).isTrue();
    }

    @Test
    void 差に理由を付けると一致でき数値が変わると理由が効かなくなる() {
        ComparisonView view = importTrial(trialCsv("90000"));
        assertThat(view.getStatus()).isEqualTo("DIFF");
        assertThat(view.getUnexplainedDiffCount()).isEqualTo(1);
        assertThat(view.isCanAgree()).isFalse();
        assertThatThrownBy(() -> comparisonService.agree(ENTITY_A, MONTH))
                .isInstanceOf(BusinessException.class);

        ReasonSaveRequest reason = new ReasonSaveRequest();
        reason.setLegalEntityId(ENTITY_A);
        reason.setTargetMonth(MONTH);
        reason.setTargetType("ACCOUNT");
        reason.setTargetKey(String.valueOf(accounts.get("4110").getId()));
        reason.setReasonCode("DATE_BASIS");
        reason.setMemo("freeeは請求日基準");
        ComparisonView reasoned = comparisonService.saveReason(reason);
        assertThat(reasoned.getUnexplainedDiffCount()).isZero();
        assertThat(reasoned.isCanAgree()).isTrue();

        // freee側の数字が変わると理由は効かなくなる
        ComparisonView changed = importTrial(trialCsv("80000"));
        assertThat(changed.getStatus()).isEqualTo("DIFF");
        assertThat(changed.getUnexplainedDiffCount()).isEqualTo(1);
        var sales = changed.getRows().stream()
                .filter(r -> "4110".equals(r.getGlAccountCode())).findFirst().orElseThrow();
        assertThat(sales.getReasonCode()).isEqualTo("DATE_BASIS");
        assertThat(sales.isReasonEffective()).isFalse();
    }

    @Test
    void 対応なし科目があると比較が終わらない() {
        String csv = trialCsv("100000") + "BS,999,謎の科目,0,0,0,0\n";
        ComparisonView view = importTrial(csv);
        assertThat(view.getStatus()).isEqualTo("INCOMPLETE");
        assertThat(view.getUnmappedAccounts()).hasSize(1);
        assertThat(view.isCanAgree()).isFalse();
        assertThatThrownBy(() -> comparisonService.agree(ENTITY_A, MONTH))
                .isInstanceOf(BusinessException.class);

        saveMapping(999L, "謎の科目", "4220");
        ComparisonView mapped = comparisonService.getComparison(ENTITY_A, MONTH);
        assertThat(mapped.getStatus()).isEqualTo("NO_DIFF");
        assertThat(mapped.isCanAgree()).isTrue();
    }

    @Test
    void 集計途中の取込では差なしと判定しない() {
        // API取込で up_to_date=false だったスナップショットを再現する
        jdbcTemplate.update("INSERT INTO t_gl_freee_trial_snapshot "
                        + "(tenant_id, legal_entity_id, target_month, source, up_to_date, up_to_date_reasons, "
                        + "freee_company_id, fetched_at, fetched_by, created_at) "
                        + "VALUES ('default', ?, ?, 'API', 0, 'depreciation_creating: 償却仕訳作成中', 99001, "
                        + "CURRENT_TIMESTAMP, 9100, CURRENT_TIMESTAMP)", ENTITY_A, MONTH);
        Long snapshotId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_gl_freee_trial_snapshot WHERE legal_entity_id = ?", Long.class, ENTITY_A);
        jdbcTemplate.update("INSERT INTO t_gl_freee_trial_row "
                        + "(tenant_id, snapshot_id, report_type, freee_account_item_id, freee_account_name, "
                        + "opening_balance, debit_amount, credit_amount, closing_balance) VALUES "
                        + "('default', ?, 'BS', 101, '普通預金', 1000000, 110000, 0, 1110000),"
                        + "('default', ?, 'BS', 201, '資本金', 1000000, 0, 0, 1000000),"
                        + "('default', ?, 'BS', 401, '仮受消費税等', 0, 0, 10000, 10000),"
                        + "('default', ?, 'PL', 301, '売上高', 0, 0, 100000, 100000)",
                snapshotId, snapshotId, snapshotId, snapshotId);

        ComparisonView view = comparisonService.getComparison(ENTITY_A, MONTH);
        assertThat(view.getStatus()).isEqualTo("INCOMPLETE");
        assertThat(view.getUpToDate()).isFalse();
        assertThat(view.isCanAgree()).isFalse();
    }

    @Test
    void freee未接続ではAPI取込が失敗しCSVへ案内する() {
        assertThatThrownBy(() -> comparisonService.importTrialFromApi(ENTITY_A, MONTH))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("freeeNotConnected");
    }

    @Test
    void 仕訳1件比較で片方のみを表示する() {
        saveMapping(501L, "消耗品費", "6170");
        importTrial(trialCsv("100000"));
        // 自社にだけある仕訳
        post(LocalDate.of(2026, 8, 15), "交通費",
                line("DEBIT", "6150", "2000"), line("CREDIT", "1120", "2000"));

        String journalCsv = """
                取引日,借貸,勘定科目名,金額,摘要
                2026-08-10,借方,普通預金,110000,売上入金
                2026-08-10,貸方,売上高,100000,売上入金
                2026-08-10,貸方,仮受消費税等,10000,売上入金
                2026-08-12,借方,消耗品費,3000,文具
                """;
        ComparisonView view = comparisonService.importJournalFromCsv(ENTITY_A, MONTH,
                new ByteArrayInputStream(journalCsv.getBytes(Charset.forName("MS932"))));

        assertThat(view.getJournal().isImported()).isTrue();
        assertThat(view.getJournal().getMatchedCount()).isEqualTo(3);
        assertThat(view.getJournal().getFreeeOnly()).hasSize(1);
        assertThat(view.getJournal().getFreeeOnly().get(0).getFreeeAccountName()).isEqualTo("消耗品費");
        assertThat(view.getJournal().getLocalOnly())
                .extracting(l -> l.getGlAccountCode())
                .containsExactlyInAnyOrder("6150", "1120");

        // 片方のみ明細にも理由を付けられる
        ReasonSaveRequest reason = new ReasonSaveRequest();
        reason.setLegalEntityId(ENTITY_A);
        reason.setTargetMonth(MONTH);
        reason.setTargetType("JOURNAL_FREEE");
        reason.setTargetKey(String.valueOf(view.getJournal().getFreeeOnly().get(0).getId()));
        reason.setReasonCode("LOCAL_MISSING");
        reason.setMemo("領収書待ち");
        ComparisonView reasoned = comparisonService.saveReason(reason);
        assertThat(reasoned.getJournal().getFreeeOnly().get(0).isReasonEffective()).isTrue();
    }

    @Test
    void 借方貸方を列で分ける仕訳帳CSVも取り込める() {
        importTrial(trialCsv("100000"));
        String journalCsv = """
                取引日,借方勘定科目名,借方金額,貸方勘定科目名,貸方金額,摘要
                2026/08/10,普通預金,110000,売上高,100000,売上入金
                2026/08/10,普通預金,0,仮受消費税等,10000,売上入金
                """;
        ComparisonView view = comparisonService.importJournalFromCsv(ENTITY_A, MONTH,
                new ByteArrayInputStream(journalCsv.getBytes(StandardCharsets.UTF_8)));
        // 借方0の行は明細にしないため、3明細すべて対応する
        assertThat(view.getJournal().getMatchedCount()).isEqualTo(3);
        assertThat(view.getJournal().getLocalOnly()).isEmpty();
        assertThat(view.getJournal().getFreeeOnly()).isEmpty();
    }

    @Test
    void 他法人の対応表は見えず他法人科目への対応は拒否する() {
        assertThat(comparisonService.listMappings(ENTITY_B)).isEmpty();
        assertThat(comparisonService.getComparison(ENTITY_B, MONTH).getStatus()).isEqualTo("NOT_IMPORTED");

        MappingSaveRequest request = new MappingSaveRequest();
        request.setLegalEntityId(ENTITY_B);
        request.setFreeeAccountItemId(101L);
        request.setFreeeAccountName("普通預金");
        request.setGlAccountId(accounts.get("1120").getId()); // 法人Aの科目
        assertThatThrownBy(() -> comparisonService.saveMapping(request))
                .isInstanceOf(BusinessException.class);
    }

    private void saveMapping(Long freeeId, String freeeName, String glCode) {
        MappingSaveRequest request = new MappingSaveRequest();
        request.setLegalEntityId(ENTITY_A);
        request.setFreeeAccountItemId(freeeId);
        request.setFreeeAccountName(freeeName);
        request.setGlAccountId(accounts.get(glCode).getId());
        comparisonService.saveMapping(request);
    }

    private void post(LocalDate date, String summary, LineRequest... lines) {
        DraftSaveRequest request = new DraftSaveRequest();
        request.setLegalEntityId(ENTITY_A);
        request.setTransactionDate(date);
        request.setEntryType("NORMAL");
        request.setSummary(summary);
        request.setLines(List.of(lines));
        entryService.postDirect(request);
    }

    private LineRequest line(String side, String code, String amount) {
        LineRequest line = new LineRequest();
        line.setSide(side);
        line.setAccountId(accounts.get(code).getId());
        line.setAmount(new BigDecimal(amount));
        return line;
    }

    private static void loginAs(Long userId, String role) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setUsername("gl-cmp-user-" + userId);
        user.setPassword("dummy");
        user.setRole(role);
        user.setStatus(1);
        LoginUser loginUser = new LoginUser(user,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)),
                "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(loginUser, null, loginUser.getAuthorities()));
    }
}
