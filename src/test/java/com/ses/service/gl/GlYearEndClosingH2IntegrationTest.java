package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlBookDtos.TrialBalanceResponse;
import com.ses.dto.gl.GlClosingDtos.MonthCloseRequest;
import com.ses.dto.gl.GlClosingDtos.MonthReopenRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalResult;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetView;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftView;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlYearEndDtos.CarryForwardView;
import com.ses.dto.gl.GlYearEndDtos.ChecklistView;
import com.ses.dto.gl.GlYearEndDtos.ConsumptionTaxSummaryView;
import com.ses.dto.gl.GlYearEndDtos.FinalizePeriodRequest;
import com.ses.dto.gl.GlYearEndDtos.IncomeTaxDraftRequest;
import com.ses.dto.gl.GlYearEndDtos.StatementNotesView;
import com.ses.dto.gl.GlYearEndDtos.StatementVersionView;
import com.ses.dto.gl.GlYearEndDtos.StatementsBundleView;
import com.ses.dto.gl.GlYearEndDtos.TaxSettlementDraftRequest;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.MonthlyClosing;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlPeriod;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.MonthlyClosingMapper;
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

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 決算整理・決算書・4等式検証・消費税集計・次期繰越・再開（#1576）の H2 結合テスト。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class GlYearEndClosingH2IntegrationTest {

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlEntryService entryService;
    @Autowired private GlBookService bookService;
    @Autowired private GlFixedAssetService fixedAssetService;
    @Autowired private GlPeriodClosingService closingService;
    @Autowired private GlYearEndService yearEndService;
    @Autowired private MonthlyClosingMapper monthlyClosingMapper;
    @Autowired private ExpenseRequestMapper expenseRequestMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final Long ENTITY_EXC = 9401L;
    private static final Long ENTITY_INC = 9402L;
    private static final Long ENTITY_LOSS = 9403L;
    private static final Long ENTITY_ZERO = 9404L;
    private static final Long ENTITY_TAX = 9405L;
    private static final Long ENTITY_SHORT = 9406L;

    @BeforeEach
    void setupAuth() {
        // 確認の一覧の文言は利用者の言語で返るため、日本語に固定する（#1612）
        org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.JAPANESE);
        // 先に走ったtestがcommitした業務の締めの行に左右されないようにする（このtestのtransactionと一緒に戻る）。
        jdbcTemplate.update("DELETE FROM t_monthly_closing WHERE tenant_id = 'default'");
        loginAs(1L, "管理者");
    }

    @AfterEach
    void clearAuth() {
        org.springframework.context.i18n.LocaleContextHolder.resetLocaleContext();
        SecurityContextHolder.clearContext();
    }

    @Test
    void 利益期2期間の決算書手計算一致と外注費切替と消費税精算と繰越と管理者再開v2が通る() throws Exception {
        GlPeriod[] ps = setupEntity(ENTITY_EXC, "架空決算EXC", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31));
        GlPeriod p1 = ps[0];
        GlPeriod p2 = ps[1];
        Map<String, AccountView> a = acctMap(ENTITY_EXC);

        // 資本金 1,000,000
        post(ENTITY_EXC, a, LocalDate.of(2026, 4, 1), "OPENING", "資本金払込",
                List.of(ln(a, "DEBIT", "1120", "1000000", null, null),
                        ln(a, "CREDIT", "3110", "1000000", null, null)));

        // 売上 1,000,000 + 仮受税 100,000（売掛金 1,100,000）
        post(ENTITY_EXC, a, LocalDate.of(2026, 5, 31), "NORMAL", "架空売上",
                List.of(ln(a, "DEBIT", "1130", "1100000", null, "架空顧客"),
                        ln(a, "CREDIT", "4110", "1000000", "SALE_10", "架空顧客"),
                        ln(a, "CREDIT", "2180", "100000", null, null)));

        // 外注費 400,000 + 仮払税 40,000（普通預金 440,000）
        post(ENTITY_EXC, a, LocalDate.of(2026, 5, 31), "NORMAL", "架空外注費",
                List.of(ln(a, "DEBIT", "5110", "400000", "PUR_10_INV", "架空BP"),
                        ln(a, "DEBIT", "1170", "40000", null, null),
                        ln(a, "CREDIT", "1120", "440000", null, null)));

        // 給料手当 200,000（普通預金 200,000）
        post(ENTITY_EXC, a, LocalDate.of(2026, 6, 30), "NORMAL", "架空給与",
                List.of(ln(a, "DEBIT", "6120", "200000", "OUT_OF_SCOPE", null),
                        ln(a, "CREDIT", "1120", "200000", null, null)));

        // 固定資産売却（PC 100,000取得 -> 0償却 -> 税抜120,000 + 税12,000で売却、売却益20,000）
        post(ENTITY_EXC, a, LocalDate.of(2026, 4, 10), "NORMAL", "備品取得",
                List.of(ln(a, "DEBIT", "1210", "100000", "OUT_OF_SCOPE", null),
                        ln(a, "CREDIT", "1120", "100000", null, null)));
        FixedAssetSaveRequest far = new FixedAssetSaveRequest();
        far.setLegalEntityId(ENTITY_EXC);
        far.setAssetCode("FA-YE1");
        far.setName("架空備品");
        far.setAssetKind("TANGIBLE");
        far.setAssetCategory("TOOLS_EQUIPMENT");
        far.setAcquisitionDate(LocalDate.of(2026, 4, 10));
        far.setInServiceDate(LocalDate.of(2026, 4, 10));
        far.setAcquisitionCost(new BigDecimal("100000"));
        far.setAccountId(a.get("1210").getId());
        far.setAccumDeprAccountId(a.get("1219").getId());
        far.setExpenseAccountId(a.get("6250").getId());
        far.setDepreciationTreatment("NORMAL");
        far.setDepreciationMethod("DECLINING_BALANCE_200");
        far.setUsefulLifeYears(4);
        far.setPostingMode("INDIRECT");
        FixedAssetView fa = fixedAssetService.createAsset(far);
        DisposalRequest sale = new DisposalRequest();
        sale.setDisposalType("SALE");
        sale.setDisposalDate(LocalDate.of(2026, 7, 1));
        sale.setSalePriceExclTax(new BigDecimal("120000"));
        sale.setSaleTaxCode("SALE_10");
        DisposalResult dr = fixedAssetService.disposeAsset(fa.getId(), sale);
        entryService.postDraft(dr.getDepreciationDraftId());
        entryService.postDraft(dr.getDisposalDraftId());

        // 帳簿のみ特例経費の消費税集計確認
        ExpenseRequest er = ExpenseRequest.builder()
                .engineerId(9401L)
                .expenseNo("EX-9401")
                .expenseDate(LocalDate.of(2026, 8, 1))
                .category("交通費")
                .amount(new BigDecimal("1100"))
                .ledgerOnlyReason("PUBLIC_TRANSIT")
                .status("支払済")
                .build();
        expenseRequestMapper.insert(er);
        postAuto(ENTITY_EXC, a, LocalDate.of(2026, 8, 1), "EXPENSE_REQUEST", er.getId(), "EXP_PAID",
                List.of(lnWithTax(a, "DEBIT", "6150", "1000", "PUR_10_INV", "100"),
                        ln(a, "DEBIT", "1170", "100", null, null),
                        ln(a, "CREDIT", "1120", "1100", null, null)));

        // 消費税集計表: 2180/1170 と一致し、固定資産売却・帳簿のみ特例が反映される
        ConsumptionTaxSummaryView taxSum = yearEndService.getConsumptionTaxSummary(ENTITY_EXC, p1.getId());
        assertThat(taxSum.isMatchesLedgerTotals()).isTrue();
        assertThat(taxSum.getEstimate().fullDeductionEligible()).isTrue();
        assertThat(taxSum.getOutputLedgerBalance()).isEqualByComparingTo("112000"); // 100,000 + 12,000
        assertThat(taxSum.getInputLedgerBalance()).isEqualByComparingTo("40100"); // 40,000 + 100
        assertThat(taxSum.getRows().stream().anyMatch(r -> r.isBookOnlyException())).isTrue();

        // 消費税精算下書き作成 & 確定 -> 2180/1170 が 0 になり、端数差額が雑収入へ
        TaxSettlementDraftRequest tsReq = new TaxSettlementDraftRequest();
        tsReq.setLegalEntityId(ENTITY_EXC);
        tsReq.setPeriodId(p1.getId());
        DraftView tsDraft = yearEndService.createTaxSettlementDraft(tsReq);
        entryService.postDraft(tsDraft.getId());
        ConsumptionTaxSummaryView afterTaxSettle = yearEndService.getConsumptionTaxSummary(ENTITY_EXC, p1.getId());
        assertThat(afterTaxSettle.getOutputLedgerBalance()).isEqualByComparingTo("0");
        assertThat(afterTaxSettle.getInputLedgerBalance()).isEqualByComparingTo("0");
        // 決算整理後の集計照合も一致（CLOSING_ADJ の精算仕訳を除外して比較するため）
        assertThat(afterTaxSettle.isMatchesLedgerTotals()).isTrue();

        // 法人税等 70,000円（住民税均等割等）
        IncomeTaxDraftRequest itReq = new IncomeTaxDraftRequest();
        itReq.setLegalEntityId(ENTITY_EXC);
        itReq.setPeriodId(p1.getId());
        itReq.setTaxAmount(new BigDecimal("70000"));
        entryService.postDraft(yearEndService.createIncomeTaxDraft(itReq).getId());

        // 決算書プレビュー: 外注費が売上原価区分、4等式すべて一致
        StatementsBundleView preview = yearEndService.previewStatements(ENTITY_EXC, p1.getId());
        assertThat(preview.getValidation().isAllValid()).isTrue();
        assertThat(preview.getIncomeStatement().getTotalRevenue()).isEqualByComparingTo("1000000");
        assertThat(preview.getIncomeStatement().getTotalCostOfSales()).isEqualByComparingTo("400000");
        assertThat(preview.getIncomeStatement().getGrossProfit()).isEqualByComparingTo("600000");
        assertThat(preview.getBalanceSheet().getTotalAssets())
                .isEqualByComparingTo(preview.getBalanceSheet().getTotalLiabilitiesAndEquity());

        // 外注費表示区分を販管費(SGA)へ切替 -> 売上原価0・販管費+400,000（営業利益は不変）
        BigDecimal opBefore = preview.getIncomeStatement().getOperatingIncome();
        SettingSaveRequest sgaSet = settingReq(ENTITY_EXC, "EXCLUSIVE", "SGA", LocalDate.of(2026, 4, 1));
        foundationService.saveSetting(sgaSet);
        StatementsBundleView sgaView = yearEndService.previewStatements(ENTITY_EXC, p1.getId());
        assertThat(sgaView.getIncomeStatement().getTotalCostOfSales()).isEqualByComparingTo("0");
        assertThat(sgaView.getIncomeStatement().getOperatingIncome()).isEqualByComparingTo(opBefore);

        // 個別注記表編集・保存 & 版スナップショット v1
        StatementNotesView notes = yearEndService.getNotes(ENTITY_EXC, p1.getId());
        notes.setOtherNotes("架空注記テスト");
        StatementNotesView stale = yearEndService.getNotes(ENTITY_EXC, p1.getId());
        yearEndService.saveNotes(ENTITY_EXC, p1.getId(), notes);
        // #1780: 同じ時に開いていた別の人の保存は、先の内容を消さずに断る
        stale.setOtherNotes("後から保存した架空注記");
        assertThatThrownBy(() -> yearEndService.saveNotes(ENTITY_EXC, p1.getId(), stale))
                .isInstanceOfSatisfying(com.ses.common.exception.BusinessException.class,
                        e -> assertThat(e.getMessageKey()).isEqualTo("error.common.optimisticLock"));
        // 取り直した版からは保存でき、続けて保存もできる
        StatementNotesView fresh = yearEndService.getNotes(ENTITY_EXC, p1.getId());
        assertThat(fresh.getOtherNotes()).isEqualTo("架空注記テスト");
        fresh = yearEndService.saveNotes(ENTITY_EXC, p1.getId(), fresh);
        yearEndService.saveNotes(ENTITY_EXC, p1.getId(), fresh);
        StatementVersionView v1 = yearEndService.saveSnapshot(ENTITY_EXC, p1.getId());
        assertThat(v1.getVersionNo()).isEqualTo(1);
        assertThat(yearEndService.getStatementVersion(v1.getId()).getNotes().getOtherNotes()).isEqualTo("架空注記テスト");

        // PDF / CSV 出力確認
        byte[] pdf = yearEndService.buildStatementsPdf(ENTITY_EXC, p1.getId(), null);
        assertThat(pdf.length).isGreaterThan(1000);
        // #1884: ページ番号と、状態の日本語の名前
        com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
        String pdfText = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
        assertThat(pdfText).contains("Page 1").contains("未確定").doesNotContain("PREVIEW");
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
        ByteArrayOutputStream csv = new ByteArrayOutputStream();
        yearEndService.writeStatementsCsv(ENTITY_EXC, p1.getId(), null, "utf8", csv);
        assertThat(csv.toString(StandardCharsets.UTF_8)).contains("資産合計").contains("当期純利益");

        // 第1期未確定時の第2期試算表は provisionalOpening = true
        TrialBalanceResponse p2Prov = bookService.getTrialBalance(ENTITY_EXC, p2.getStartDate(), p2.getEndDate(), true);
        assertThat(p2Prov.isProvisionalOpening()).isTrue();

        // 月締め未完了の間はチェックリストが BLOCKER を含み、申告期限目安は期末+2か月
        ChecklistView chkOpen = yearEndService.getChecklist(ENTITY_EXC, p1.getId());
        assertThat(chkOpen.isAllOk()).isFalse();
        assertThat(chkOpen.getTaxFilingDeadline()).isEqualTo(LocalDate.of(2027, 5, 31));

        // 仮繰越を保存し、t_gl_carry_forward を故意に改ざん -> 第2期の検証式4が不一致になることを確認
        CarryForwardView provCf = yearEndService.executeProvisionalCarryForward(ENTITY_EXC, p1.getId());
        assertThat(provCf.isProvisional()).isTrue();
        jdbcTemplate.update("UPDATE t_gl_carry_forward SET balances_json = '{\"1120\":999}' WHERE id = ?", provCf.getId());
        StatementsBundleView p2Broken = yearEndService.previewStatements(ENTITY_EXC, p2.getId());
        assertThat(p2Broken.getValidation().isAllValid()).isFalse();
        assertThat(p2Broken.getValidation().getEquations().stream()
                .filter(e -> "EQ_PRIOR_CLOSING_EQUALS_OPENING".equals(e.getCode()))
                .findFirst().orElseThrow().isValid()).isFalse();

        // 仮繰越を正常値へ戻し、全12か月を締めて第1期確定・本繰越
        yearEndService.executeProvisionalCarryForward(ENTITY_EXC, p1.getId());
        closeAllMonths(ENTITY_EXC, p1);
        FinalizePeriodRequest finReq = new FinalizePeriodRequest();
        finReq.setLegalEntityId(ENTITY_EXC);
        finReq.setPeriodId(p1.getId());
        finReq.setReason("第1期決算確定");
        assertThat(yearEndService.getChecklist(ENTITY_EXC, p1.getId()).getItems().stream()
                .filter(i -> "BLOCKER".equals(i.getLevel()) && !i.isOk())
                .map(i -> i.getCode() + ":" + i.getDetail()).toList()).isEmpty();
        StatementsBundleView finV2 = yearEndService.finalizeAndCarryForward(finReq);
        assertThat(finV2.getVersionNo()).isEqualTo(2);
        assertThat(finV2.getStatementStatus()).isEqualTo("FINALIZED");

        // 確定後は第2期の provisionalOpening = false、かつ検証4式すべて一致
        TrialBalanceResponse p2Final = bookService.getTrialBalance(ENTITY_EXC, p2.getStartDate(), p2.getEndDate(), true);
        assertThat(p2Final.isProvisionalOpening()).isFalse();
        StatementsBundleView p2Stmt = yearEndService.previewStatements(ENTITY_EXC, p2.getId());
        assertThat(p2Stmt.getValidation().isAllValid()).isTrue();

        // 一般ロールの再開は 403 拒否
        loginAs(2L, "営業");
        assertThatThrownBy(() -> closingService.reopenPeriod(p1.getId(), "不正再開"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("adminOnlyReopen");

        // 管理者の再開 -> CARRY_FORWARD 取消、is_provisional=1、closing_entry_id=null
        loginAs(1L, "管理者");
        closingService.reopenPeriod(p1.getId(), "期末調整修正のため再開");
        CarryForwardView afterReopen = yearEndService.getCarryForward(ENTITY_EXC, p1.getId());
        assertThat(afterReopen.isProvisional()).isTrue();
        assertThat(afterReopen.getClosingEntryId()).isNull();

        // 再確定 -> v3 を追記保存し、v1/v2 は不変のまま残る
        StatementsBundleView finV3 = yearEndService.finalizeAndCarryForward(finReq);
        assertThat(finV3.getVersionNo()).isEqualTo(3);
        assertThat(yearEndService.listStatementVersions(ENTITY_EXC, p1.getId())).hasSize(3);
        assertThat(yearEndService.getStatementVersion(finV2.getStatementId()).getStatementStatus()).isEqualTo("FINALIZED");
    }

    @Test
    void 決算前確認の一覧は利用者の言語で返り日本語が残らない() {
        Long entity = 9423L;
        GlPeriod p = setupEntity(entity, "Demo Entity", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        jdbcTemplate.update("UPDATE t_gl_period SET name = CONCAT('FY', id) WHERE legal_entity_id = ?", entity);
        Long nextId = jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_gl_period WHERE legal_entity_id = ?", Long.class, entity);
        for (String tag : List.of("en", "zh-CN", "ko")) {
            org.springframework.context.i18n.LocaleContextHolder.setLocale(java.util.Locale.forLanguageTag(tag));
            for (Long periodId : List.of(p.getId(), nextId)) {
                for (com.ses.dto.gl.GlYearEndDtos.ChecklistItem item : yearEndService.getChecklist(entity, periodId).getItems()) {
                    assertThat(item.getLabel() + item.getDetail()).as("%s %s", tag, item.getCode())
                            .isNotBlank().doesNotContainPattern("[ぁ-んァ-ヶ]").doesNotContain("gl.yearEnd").doesNotContainPattern("\\{\\d");
                    if (!"zh-CN".equals(tag)) {
                        assertThat(item.getLabel() + item.getDetail()).as("%s %s", tag, item.getCode()).doesNotContainPattern("[一-龠]");
                    }
                }
            }
        }
        // 株主資本等変動計算書の行には、画面で訳すための種類が付く（以前に保存した版でも同じ）
        assertThat(yearEndService.previewStatements(entity, p.getId()).getEquityChanges().getRows())
                .extracting(com.ses.dto.gl.GlYearEndDtos.EquityChangeRow::getCode)
                .containsExactly("OPENING", "ISSUED", "DIVIDEND", "NET_INCOME", "OTHER", "TOTAL_CHANGE", "ENDING");
    }

    @Test
    void 配当の仕訳は剰余金の配当の行に出てほかの減少はその他増減に出る() {
        Long entity = 9422L;
        GlPeriod[] periods = setupEntity(entity, "架空配当社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31));
        GlPeriod p = periods[0];
        Map<String, AccountView> a = acctMap(entity);
        post(entity, a, LocalDate.of(2026, 4, 1), "OPENING", "期首",
                List.of(ln(a, "DEBIT", "1120", "1000000", null, null), ln(a, "CREDIT", "3130", "1000000", null, null)));
        post(entity, a, LocalDate.of(2026, 5, 1), "NORMAL", "売上",
                List.of(ln(a, "DEBIT", "1120", "300000", null, null), ln(a, "CREDIT", "4110", "300000", "OUT_OF_SCOPE", null)));
        // 資本準備金への振替は配当ではない
        post(entity, a, LocalDate.of(2026, 6, 1), "NORMAL", "準備金への振替",
                List.of(ln(a, "DEBIT", "3130", "50000", null, null), ln(a, "CREDIT", "3120", "50000", null, null)));

        com.ses.dto.gl.GlYearEndDtos.DividendDraftRequest req = new com.ses.dto.gl.GlYearEndDtos.DividendDraftRequest();
        req.setLegalEntityId(entity);
        req.setPeriodId(p.getId());
        req.setTransactionDate(LocalDate.of(2026, 6, 25));
        req.setAmount(new BigDecimal("200000"));
        req.setCreditAccountId(a.get("2160").getId());
        EntryView dividend = entryService.postDraft(yearEndService.createDividendDraft(req).getId());

        StatementsBundleView b = yearEndService.previewStatements(entity, p.getId());
        assertThat(b.getValidation().isAllValid()).isTrue();
        assertThat(equity(b, "剰余金の配当")).isEqualByComparingTo("-200000");
        assertThat(equity(b, "当期純利益")).isEqualByComparingTo("300000");
        // 会計期間の初日の開始仕訳 1,000,000 は、従来どおり期中の増減として「その他増減」に入る
        assertThat(equity(b, "その他増減")).isEqualByComparingTo("950000");
        assertThat(equity(b, "当期末残高")).isEqualByComparingTo("1050000");

        // 訂正はできず、取り消すと0に戻る
        com.ses.dto.gl.GlJournalDtos.CorrectRequest correct = new com.ses.dto.gl.GlJournalDtos.CorrectRequest();
        correct.setReason("訂正");
        correct.setCorrectedDate(LocalDate.of(2026, 6, 25));
        correct.setCorrectedSummary("訂正");
        correct.setCorrectedLines(List.of(ln(a, "DEBIT", "3130", "1", null, null), ln(a, "CREDIT", "2160", "1", null, null)));
        assertThatThrownBy(() -> entryService.correctEntry(dividend.getId(), correct))
                .hasMessageContaining("yearEndEntryReverseOnly");
        com.ses.dto.gl.GlJournalDtos.ReverseRequest reverse = new com.ses.dto.gl.GlJournalDtos.ReverseRequest();
        reverse.setReason("架空の取消");
        entryService.reverseEntry(dividend.getId(), reverse);
        StatementsBundleView after = yearEndService.previewStatements(entity, p.getId());
        assertThat(equity(after, "剰余金の配当")).isEqualByComparingTo("0");
        assertThat(equity(after, "その他増減")).isEqualByComparingTo("950000");
        assertThat(after.getValidation().isAllValid()).isTrue();

        // 期の外の日付・損益の科目は断る
        req.setTransactionDate(LocalDate.of(2027, 4, 1));
        assertThatThrownBy(() -> yearEndService.createDividendDraft(req)).hasMessageContaining("dividendDateOutOfPeriod");
        req.setTransactionDate(LocalDate.of(2026, 6, 25));
        req.setCreditAccountId(a.get("4110").getId());
        assertThatThrownBy(() -> yearEndService.createDividendDraft(req)).hasMessageContaining("dividendAccountInvalid");
    }

    private static BigDecimal equity(StatementsBundleView b, String label) {
        return b.getEquityChanges().getRows().stream().filter(r -> label.equals(r.getLabel())).findFirst().orElseThrow()
                .getValues().get("3130");
    }

    @Test
    void 赤字期とゼロ利益期の繰越利益剰余金向きおよび税込経理精算が正しい() {
        // 1. 赤字期（売上100,000 - 給与250,000 = -150,000）
        GlPeriod pLoss = setupEntity(ENTITY_LOSS, "架空赤字社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aL = acctMap(ENTITY_LOSS);
        post(ENTITY_LOSS, aL, LocalDate.of(2026, 4, 1), "OPENING", "資本金",
                List.of(ln(aL, "DEBIT", "1120", "500000", null, null),
                        ln(aL, "CREDIT", "3110", "500000", null, null)));
        post(ENTITY_LOSS, aL, LocalDate.of(2026, 5, 1), "NORMAL", "売上",
                List.of(ln(aL, "DEBIT", "1120", "100000", null, null),
                        ln(aL, "CREDIT", "4110", "100000", "OUT_OF_SCOPE", null)));
        post(ENTITY_LOSS, aL, LocalDate.of(2026, 5, 2), "NORMAL", "給与",
                List.of(ln(aL, "DEBIT", "6120", "250000", "OUT_OF_SCOPE", null),
                        ln(aL, "CREDIT", "1120", "250000", null, null)));
        closeAllMonths(ENTITY_LOSS, pLoss);
        FinalizePeriodRequest fl = new FinalizePeriodRequest();
        fl.setLegalEntityId(ENTITY_LOSS);
        fl.setPeriodId(pLoss.getId());
        StatementsBundleView lossStmt = yearEndService.finalizeAndCarryForward(fl);
        assertThat(lossStmt.getIncomeStatement().getNetIncome()).isEqualByComparingTo("-150000");
        assertThat(lossStmt.getBalanceSheet().getEquityRows().stream()
                .filter(r -> "3130".equals(r.getAccountCode())).findFirst().orElseThrow().getAmount())
                .isEqualByComparingTo("-150000");

        // 2. ゼロ利益期（損益0 -> CARRY_FORWARD 仕訳は作らず確定）
        GlPeriod pZero = setupEntity(ENTITY_ZERO, "架空ゼロ社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aZ = acctMap(ENTITY_ZERO);
        post(ENTITY_ZERO, aZ, LocalDate.of(2026, 4, 1), "OPENING", "資本金",
                List.of(ln(aZ, "DEBIT", "1120", "300000", null, null),
                        ln(aZ, "CREDIT", "3110", "300000", null, null)));
        closeAllMonths(ENTITY_ZERO, pZero);
        FinalizePeriodRequest fz = new FinalizePeriodRequest();
        fz.setLegalEntityId(ENTITY_ZERO);
        fz.setPeriodId(pZero.getId());
        StatementsBundleView zeroStmt = yearEndService.finalizeAndCarryForward(fz);
        assertThat(zeroStmt.getIncomeStatement().getNetIncome()).isEqualByComparingTo("0");
        assertThat(yearEndService.getCarryForward(ENTITY_ZERO, pZero.getId()).getClosingEntryId()).isNull();

        // 3. 税込経理方式（課税売上税込1,100,000 / 課税仕入税込440,000 -> 税抜換算と租税公課/未払消費税等）
        GlPeriod pInc = setupEntity(ENTITY_INC, "架空税込社", "INCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aI = acctMap(ENTITY_INC);
        post(ENTITY_INC, aI, LocalDate.of(2026, 5, 1), "NORMAL", "税込売上",
                List.of(ln(aI, "DEBIT", "1120", "1100000", null, null),
                        lnWithTax(aI, "CREDIT", "4110", "1100000", "SALE_10", "0")));
        post(ENTITY_INC, aI, LocalDate.of(2026, 5, 2), "NORMAL", "税込外注",
                List.of(lnWithTax(aI, "DEBIT", "5110", "440000", "PUR_10_INV", "0"),
                        ln(aI, "CREDIT", "1120", "440000", null, null)));
        ConsumptionTaxSummaryView incSum = yearEndService.getConsumptionTaxSummary(ENTITY_INC, pInc.getId());
        assertThat(incSum.isMatchesLedgerTotals()).isTrue();
        assertThat(incSum.getEstimate().taxableSalesExcl()).isEqualByComparingTo("1000000");
        assertThat(incSum.getEstimate().estimatedNationalTax()).isEqualByComparingTo("46800"); // 78,000 - 31,200 = 46,800
        assertThat(incSum.getEstimate().estimatedLocalTax()).isEqualByComparingTo("13200");   // 46,800 * 22 / 78 = 13,200
        TaxSettlementDraftRequest incTs = new TaxSettlementDraftRequest();
        incTs.setLegalEntityId(ENTITY_INC);
        incTs.setPeriodId(pInc.getId());
        DraftView incDraft = yearEndService.createTaxSettlementDraft(incTs);
        assertThat(incDraft.getLines().stream().anyMatch(l -> "6240".equals(l.getAccountCode()))).isTrue();
        assertThat(incDraft.getLines().stream().anyMatch(l -> "2150".equals(l.getAccountCode()))).isTrue();
    }

    @Test
    void 消費税95パーセント境界と5億円年換算境界を厳密判定する() {
        // 12か月期: 課税売上 95,000,000 + 非課税受取利息 5,000,000 -> 95.00% 適格
        GlPeriod p12 = setupEntity(ENTITY_TAX, "架空税判定社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aT = acctMap(ENTITY_TAX);
        post(ENTITY_TAX, aT, LocalDate.of(2026, 5, 1), "NORMAL", "課税売上",
                List.of(ln(aT, "DEBIT", "1120", "104500000", null, null),
                        ln(aT, "CREDIT", "4110", "95000000", "SALE_10", null),
                        ln(aT, "CREDIT", "2180", "9500000", null, null)));
        post(ENTITY_TAX, aT, LocalDate.of(2026, 5, 1), "NORMAL", "預金利息",
                List.of(ln(aT, "DEBIT", "1120", "5000000", null, null),
                        ln(aT, "CREDIT", "4210", "5000000", "NON_TAXABLE", null)));
        ConsumptionTaxSummaryView ok95 = yearEndService.getConsumptionTaxSummary(ENTITY_TAX, p12.getId());
        assertThat(ok95.getEstimate().atLeast95Percent()).isTrue();
        assertThat(ok95.getEstimate().fullDeductionEligible()).isTrue();

        // 非課税受取利息を 1円 追加 -> 95% 未満で対象外（見積税額は null）
        post(ENTITY_TAX, aT, LocalDate.of(2026, 5, 2), "NORMAL", "預金利息追加",
                List.of(ln(aT, "DEBIT", "1120", "1", null, null),
                        ln(aT, "CREDIT", "4210", "1", "NON_TAXABLE", null)));
        ConsumptionTaxSummaryView ng95 = yearEndService.getConsumptionTaxSummary(ENTITY_TAX, p12.getId());
        assertThat(ng95.getEstimate().atLeast95Percent()).isFalse();
        assertThat(ng95.getEstimate().fullDeductionEligible()).isFalse();
        assertThat(ng95.getEstimate().estimatedTotalTax()).isNull();

        // 6か月短期事業年度: 250,000,000円（年換算5億円）は適格、+1円は対象外
        GlPeriod p6 = setupEntity(ENTITY_SHORT, "架空短期社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2026, 9, 30),
                LocalDate.of(2026, 10, 1), LocalDate.of(2027, 9, 30))[0];
        Map<String, AccountView> aS = acctMap(ENTITY_SHORT);
        post(ENTITY_SHORT, aS, LocalDate.of(2026, 6, 1), "NORMAL", "課税売上2.5億",
                List.of(ln(aS, "DEBIT", "1120", "275000000", null, null),
                        ln(aS, "CREDIT", "4110", "250000000", "SALE_10", null),
                        ln(aS, "CREDIT", "2180", "25000000", null, null)));
        assertThat(yearEndService.getConsumptionTaxSummary(ENTITY_SHORT, p6.getId()).getEstimate().within500Million()).isTrue();

        post(ENTITY_SHORT, aS, LocalDate.of(2026, 6, 2), "NORMAL", "課税売上1円",
                List.of(ln(aS, "DEBIT", "1120", "1", null, null),
                        ln(aS, "CREDIT", "4110", "1", "SALE_10", null)));
        ConsumptionTaxSummaryView over500 = yearEndService.getConsumptionTaxSummary(ENTITY_SHORT, p6.getId());
        assertThat(over500.getEstimate().within500Million()).isFalse();
        assertThat(over500.getEstimate().estimatedTotalTax()).isNull();
    }

    @Test
    void レビュー指摘_高2_高3_高4_中3_中5_中7_低_回帰テスト() {
        final Long entityRv = 9407L;
        GlPeriod[] ps = setupEntity(entityRv, "架空レビュー社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31));
        GlPeriod p1 = ps[0];
        GlPeriod p2 = ps[1];
        Map<String, AccountView> a = acctMap(entityRv);

        post(entityRv, a, LocalDate.of(2026, 4, 1), "OPENING", "資本金",
                List.of(ln(a, "DEBIT", "1120", "500000", null, null),
                        ln(a, "CREDIT", "3110", "500000", null, null)));
        post(entityRv, a, LocalDate.of(2026, 5, 1), "NORMAL", "第1期売上",
                List.of(ln(a, "DEBIT", "1120", "110000", null, null),
                        ln(a, "CREDIT", "4110", "100000", "SALE_10", null),
                        ln(a, "CREDIT", "2180", "10000", null, null)));
        // 第2期 4月売上（中3: 期中仮期首残高では 3130 ではなく 4110 期首残に残る）
        post(entityRv, a, LocalDate.of(2027, 4, 15), "NORMAL", "第2期4月売上",
                List.of(ln(a, "DEBIT", "1120", "50000", null, null),
                        ln(a, "CREDIT", "4110", "50000", "OUT_OF_SCOPE", null)));

        // 中3: 第1期未確定時に第2期5月で試算表を開くと、第1期損益(100,000)のみ3130へ、第2期4月(50,000)は4110期首へ入る
        TrialBalanceResponse mayTb = bookService.getTrialBalance(entityRv,
                LocalDate.of(2027, 5, 1), LocalDate.of(2027, 5, 31), true);
        assertThat(mayTb.isProvisionalOpening()).isTrue();
        assertThat(mayTb.getRows().stream()
                .filter(r -> "3130".equals(r.getAccountCode()))
                .findFirst().orElseThrow()
                .getOpeningCredit()).isEqualByComparingTo("100000");
        assertThat(mayTb.getRows().stream()
                .filter(r -> "4110".equals(r.getAccountCode()))
                .findFirst().orElseThrow()
                .getOpeningCredit()).isEqualByComparingTo("50000");

        // 高4: 前期繰越がない/仮繰越の間、第2期の検証式4は不一致
        StatementsBundleView p2NoCf = yearEndService.previewStatements(entityRv, p2.getId());
        assertThat(p2NoCf.getValidation().getEquations().stream()
                .filter(e -> "EQ_PRIOR_CLOSING_EQUALS_OPENING".equals(e.getCode()))
                .findFirst().orElseThrow().isValid()).isFalse();
        yearEndService.executeProvisionalCarryForward(entityRv, p1.getId());
        StatementsBundleView p2ProvCf = yearEndService.previewStatements(entityRv, p2.getId());
        assertThat(p2ProvCf.getValidation().getEquations().stream()
                .filter(e -> "EQ_PRIOR_CLOSING_EQUALS_OPENING".equals(e.getCode()))
                .findFirst().orElseThrow().isValid()).isFalse();

        // 高4: 前期(p1)未確定のまま後期(p2)確定は409
        FinalizePeriodRequest finP2 = new FinalizePeriodRequest();
        finP2.setLegalEntityId(entityRv);
        finP2.setPeriodId(p2.getId());
        assertThatThrownBy(() -> yearEndService.finalizeAndCarryForward(finP2))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("prevPeriodNotFinalized");

        // 高2: closingService.finalizePeriod は月締め未完時にチェックリストで拒否する
        assertThatThrownBy(() -> closingService.finalizePeriod(p1.getId(), "バイパス試行"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("checklistFailed");

        // 中7・中3: 仮払金(1160)・前期未確定が BLOCKER になること（立替金1150ではない）
        post(entityRv, a, LocalDate.of(2026, 6, 1), "NORMAL", "仮払テスト",
                List.of(ln(a, "DEBIT", "1160", "1000", null, null),
                        ln(a, "CREDIT", "1120", "1000", null, null)));
        ChecklistView chkSusp = yearEndService.getChecklist(entityRv, p1.getId());
        assertThat(chkSusp.getItems().stream()
                .filter(i -> "SUSPENSE_ZERO".equals(i.getCode()))
                .findFirst().orElseThrow()
                .getLevel()).isEqualTo("BLOCKER");
        ChecklistView chkP2 = yearEndService.getChecklist(entityRv, p2.getId());
        assertThat(chkP2.getItems().stream()
                .filter(i -> "PREV_PERIOD_FINALIZED".equals(i.getCode()))
                .findFirst().orElseThrow()
                .getLevel()).isEqualTo("BLOCKER");
        // 仮払金精算して0に戻す
        post(entityRv, a, LocalDate.of(2026, 6, 2), "NORMAL", "仮払精算",
                List.of(ln(a, "DEBIT", "1120", "1000", null, null),
                        ln(a, "CREDIT", "1160", "1000", null, null)));

        // 中5: 消費税精算・法人税等の二重下書き作成は409
        TaxSettlementDraftRequest tsReq = new TaxSettlementDraftRequest();
        tsReq.setLegalEntityId(entityRv);
        tsReq.setPeriodId(p1.getId());
        DraftView ts1 = yearEndService.createTaxSettlementDraft(tsReq);
        assertThatThrownBy(() -> yearEndService.createTaxSettlementDraft(tsReq))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("taxSettlementAlreadyExists");
        entryService.postDraft(ts1.getId());
        assertThatThrownBy(() -> yearEndService.createTaxSettlementDraft(tsReq))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("taxSettlementAlreadyExists");

        IncomeTaxDraftRequest itReq = new IncomeTaxDraftRequest();
        itReq.setLegalEntityId(entityRv);
        itReq.setPeriodId(p1.getId());
        itReq.setTaxAmount(new BigDecimal("70000"));
        DraftView it1 = yearEndService.createIncomeTaxDraft(itReq);
        assertThatThrownBy(() -> yearEndService.createIncomeTaxDraft(itReq))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("incomeTaxAlreadyExists");
        entryService.postDraft(it1.getId());
        assertThatThrownBy(() -> yearEndService.createIncomeTaxDraft(itReq))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("incomeTaxAlreadyExists");

        // 高2: closingService.finalizePeriod 経由で正規の決算書・繰越が作成される
        closeAllMonths(entityRv, p1);
        closingService.finalizePeriod(p1.getId(), "正規確定");
        assertThat(yearEndService.listStatementVersions(entityRv, p1.getId())).hasSize(1);
        CarryForwardView cfP1 = yearEndService.getCarryForward(entityRv, p1.getId());
        assertThat(cfP1.isProvisional()).isFalse();
        assertThat(cfP1.getClosingEntryId()).isNotNull();

        // 高3: 確定済み期への仮繰越は409
        assertThatThrownBy(() -> yearEndService.executeProvisionalCarryForward(entityRv, p1.getId()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("finalized");

        // 高3: closing_entry_id が NULL に改ざんされても reopen で CARRY_FORWARD が取り消され、再確定で3130が二重計上されない
        jdbcTemplate.update("UPDATE t_gl_carry_forward SET closing_entry_id = NULL WHERE id = ?", cfP1.getId());
        closingService.reopenPeriod(p1.getId(), "高3二重防御確認");
        BigDecimal reAfterReopen = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE -l.amount END), 0) "
                        + "FROM t_gl_line l JOIN t_gl_entry e ON e.id = l.entry_id "
                        + "JOIN m_gl_account ac ON ac.id = l.account_id "
                        + "WHERE e.tenant_id = 'default' AND e.legal_entity_id = ? AND ac.code = '3130'",
                BigDecimal.class, entityRv);
        assertThat(reAfterReopen).isEqualByComparingTo("0");
        closingService.finalizePeriod(p1.getId(), "高3再確定");
        BigDecimal reAfterRefin = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(CASE WHEN l.side = 'CREDIT' THEN l.amount ELSE -l.amount END), 0) "
                        + "FROM t_gl_line l JOIN t_gl_entry e ON e.id = l.entry_id "
                        + "JOIN m_gl_account ac ON ac.id = l.account_id "
                        + "WHERE e.tenant_id = 'default' AND e.legal_entity_id = ? AND ac.code = '3130'",
                BigDecimal.class, entityRv);
        assertThat(reAfterRefin).isEqualByComparingTo("30000"); // 100,000 - 70,000

        // 高4: p2 確定後は p1 の再開を409で拒否
        closeAllMonths(entityRv, p2);
        yearEndService.finalizeAndCarryForward(finP2);
        assertThatThrownBy(() -> closingService.reopenPeriod(p1.getId(), "逆順再開試行"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("nextPeriodFinalizedCannotReopen");

        // 低: 申告期限目安は月末基準（期末+2か月の月末）
        GlPeriod pJun = setupEntity(9408L, "架空6月決算", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 7, 1), LocalDate.of(2027, 6, 30),
                LocalDate.of(2027, 7, 1), LocalDate.of(2028, 6, 30))[0];
        assertThat(yearEndService.getChecklist(9408L, pJun.getId()).getTaxFilingDeadline())
                .isEqualTo(LocalDate.of(2027, 8, 31));
        GlPeriod pFeb = setupEntity(9409L, "架空2月決算", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 3, 1), LocalDate.of(2027, 2, 28),
                LocalDate.of(2027, 3, 1), LocalDate.of(2028, 2, 29))[0];
        assertThat(yearEndService.getChecklist(9409L, pFeb.getId()).getTaxFilingDeadline())
                .isEqualTo(LocalDate.of(2027, 4, 30));
        GlPeriod pNov = setupEntity(9410L, "架空11月決算", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2025, 12, 1), LocalDate.of(2026, 11, 30),
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 11, 30))[0];
        assertThat(yearEndService.getChecklist(9410L, pNov.getId()).getTaxFilingDeadline())
                .isEqualTo(LocalDate.of(2027, 1, 31));
    }

    @Test
    void 第2回レビュー指摘_中2_中4_中5_低1_低5_回帰テスト() {
        // 中2: 課税仕入(1170含む)の手動 CLOSING_ADJ があっても消費税精算下書きは作成でき、集計照合も一致する
        Long eTaxAdj = 9411L;
        GlPeriod pTaxAdj = setupEntity(eTaxAdj, "架空手動決算税", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aTax = acctMap(eTaxAdj);
        post(eTaxAdj, aTax, LocalDate.of(2026, 5, 1), "NORMAL", "売上",
                List.of(ln(aTax, "DEBIT", "1120", "1100000", null, null),
                        ln(aTax, "CREDIT", "4110", "1000000", "SALE_10", null),
                        ln(aTax, "CREDIT", "2180", "100000", null, null)));
        post(eTaxAdj, aTax, LocalDate.of(2027, 3, 31), "CLOSING_ADJ", "手動の未着外注費決算整理",
                List.of(lnWithTax(aTax, "DEBIT", "5110", "100000", "PUR_10_INV", "10000"),
                        ln(aTax, "DEBIT", "1170", "10000", null, null),
                        ln(aTax, "CREDIT", "1120", "110000", null, null)));
        TaxSettlementDraftRequest tsReq = new TaxSettlementDraftRequest();
        tsReq.setLegalEntityId(eTaxAdj);
        tsReq.setPeriodId(pTaxAdj.getId());
        DraftView tsDraft = yearEndService.createTaxSettlementDraft(tsReq);
        assertThat(jdbcTemplate.queryForObject(
                "SELECT source_type FROM t_gl_draft WHERE id = ?", String.class, tsDraft.getId()))
                .isEqualTo("YEAR_END_TAX_SETTLEMENT");
        EntryView tsPosted = entryService.postDraft(tsDraft.getId());
        assertThat(tsPosted.getSourceType()).isEqualTo("YEAR_END_TAX_SETTLEMENT");
        ConsumptionTaxSummaryView tsSum = yearEndService.getConsumptionTaxSummary(eTaxAdj, pTaxAdj.getId());
        assertThat(tsSum.isMatchesLedgerTotals()).isTrue();
        assertThatThrownBy(() -> yearEndService.createTaxSettlementDraft(tsReq))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("taxSettlementAlreadyExists");

        // 中4: 未取込の銀行口座は残高0ならOK、残高ありなら「未取込」+残高でBLOCKER、理由付きなら確定可
        Long eBank = 9412L;
        GlPeriod pBank = setupEntity(eBank, "架空銀行未取込", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aBank = acctMap(eBank);
        jdbcTemplate.update(
                "INSERT INTO t_issuer_bank_account (id, legal_entity_id, bank_name, branch_name, account_type, account_number, account_holder_kana, deleted_flag) "
                        + "VALUES (941201, ?, '架空未使用銀行', '本店', '普通', '0001111', 'カブシキガイシャカクー', 0)", eBank);
        var zeroBankChk = yearEndService.getChecklist(eBank, pBank.getId()).getItems().stream()
                .filter(i -> "BANK_RECONCILED".equals(i.getCode())).findFirst().orElseThrow();
        assertThat(zeroBankChk.isOk()).isTrue();
        assertThat(zeroBankChk.getLevel()).isEqualTo("OK");

        LineRequest bankLine = ln(aBank, "DEBIT", "1120", "50000", null, null);
        bankLine.setSubledgerType("BANK_ACCOUNT");
        bankLine.setSubledgerId(941201L);
        post(eBank, aBank, LocalDate.of(2026, 4, 1), "OPENING", "口座開始残高",
                List.of(bankLine, ln(aBank, "CREDIT", "3110", "50000", null, null)));
        var nonZeroBankChk = yearEndService.getChecklist(eBank, pBank.getId()).getItems().stream()
                .filter(i -> "BANK_RECONCILED".equals(i.getCode())).findFirst().orElseThrow();
        assertThat(nonZeroBankChk.isOk()).isFalse();
        assertThat(nonZeroBankChk.getLevel()).isEqualTo("BLOCKER");
        assertThat(nonZeroBankChk.isOverridable()).isTrue();
        assertThat(nonZeroBankChk.getDetail()).contains("未取込").contains("50,000").doesNotContain("差額 ¥0");
        closeAllMonths(eBank, pBank);
        FinalizePeriodRequest finBankNoReason = new FinalizePeriodRequest();
        finBankNoReason.setLegalEntityId(eBank);
        finBankNoReason.setPeriodId(pBank.getId());
        assertThatThrownBy(() -> yearEndService.finalizeAndCarryForward(finBankNoReason))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("checklistFailed");
        FinalizePeriodRequest finBankOk = new FinalizePeriodRequest();
        finBankOk.setLegalEntityId(eBank);
        finBankOk.setPeriodId(pBank.getId());
        finBankOk.setBankOverrideReason("残高証明書で確認済");
        assertThat(yearEndService.finalizeAndCarryForward(finBankOk).getStatementStatus()).isEqualTo("FINALIZED");

        // 中5: 取引先未設定の買掛金残高は BLOCKER、取引先設定済なら OK
        Long eAp = 9413L;
        GlPeriod pAp = setupEntity(eAp, "架空買掛補助", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aAp = acctMap(eAp);
        post(eAp, aAp, LocalDate.of(2026, 4, 1), "OPENING", "資本金",
                List.of(ln(aAp, "DEBIT", "1120", "500000", null, null),
                        ln(aAp, "CREDIT", "3110", "500000", null, null)));
        post(eAp, aAp, LocalDate.of(2026, 5, 1), "NORMAL", "取引先なし買掛",
                List.of(ln(aAp, "DEBIT", "5110", "100000", "OUT_OF_SCOPE", null),
                        ln(aAp, "CREDIT", "2110", "100000", null, null)));
        var apNg = yearEndService.getChecklist(eAp, pAp.getId()).getItems().stream()
                .filter(i -> "SUBLEDGER_MATCH".equals(i.getCode())).findFirst().orElseThrow();
        assertThat(apNg.isOk()).isFalse();
        assertThat(apNg.getLevel()).isEqualTo("BLOCKER");
        assertThat(apNg.getDetail()).contains("取引先未設定残高あり").contains("100,000");
        FinalizePeriodRequest finAp = new FinalizePeriodRequest();
        finAp.setLegalEntityId(eAp);
        finAp.setPeriodId(pAp.getId());
        assertThatThrownBy(() -> yearEndService.finalizeAndCarryForward(finAp))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("checklistFailed");
        // 未設定買掛を消して取引先設定済の買掛を計上 -> OK
        entryService.reverseEntry(
                jdbcTemplate.queryForObject(
                        "SELECT id FROM t_gl_entry WHERE tenant_id='default' AND legal_entity_id=? AND summary='取引先なし買掛'",
                        Long.class, eAp),
                new com.ses.dto.gl.GlJournalDtos.ReverseRequest() {{ setReason("取引先設定し直し"); }});
        post(eAp, aAp, LocalDate.of(2026, 5, 2), "NORMAL", "取引先あり買掛",
                List.of(ln(aAp, "DEBIT", "5110", "80000", "OUT_OF_SCOPE", "架空BP"),
                        ln(aAp, "CREDIT", "2110", "80000", null, "架空BP")));
        var apOk = yearEndService.getChecklist(eAp, pAp.getId()).getItems().stream()
                .filter(i -> "SUBLEDGER_MATCH".equals(i.getCode())).findFirst().orElseThrow();
        assertThat(apOk.isOk()).isTrue();
        closeAllMonths(eAp, pAp);
        assertThat(yearEndService.finalizeAndCarryForward(finAp).getStatementStatus()).isEqualTo("FINALIZED");

        // 低1: 期番号に空きがある（第1期の次が第3期）場合でも、日付順に順序制御・式4・仮期首・再開拒否が効く
        Long eGap = 9414L;
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-9414', '架空番号空き社', '事業部', '2020-01-01', '有効', 0)", eGap);
        foundationService.saveSetting(settingReq(eGap, "EXCLUSIVE", "COST_OF_SALES", LocalDate.of(2026, 4, 1)));
        foundationService.initializeDefaultAccounts(eGap);
        PeriodSaveRequest g1 = new PeriodSaveRequest();
        g1.setLegalEntityId(eGap);
        g1.setPeriodNumber(1);
        g1.setName("第1期");
        g1.setStartDate(LocalDate.of(2026, 4, 1));
        g1.setEndDate(LocalDate.of(2027, 3, 31));
        GlPeriod gp1 = foundationService.createPeriod(g1);
        PeriodSaveRequest g3 = new PeriodSaveRequest();
        g3.setLegalEntityId(eGap);
        g3.setPeriodNumber(3);
        g3.setName("第3期");
        g3.setStartDate(LocalDate.of(2027, 4, 1));
        g3.setEndDate(LocalDate.of(2028, 3, 31));
        GlPeriod gp3 = foundationService.createPeriod(g3);
        Map<String, AccountView> aGap = acctMap(eGap);
        post(eGap, aGap, LocalDate.of(2026, 4, 1), "OPENING", "資本金",
                List.of(ln(aGap, "DEBIT", "1120", "500000", null, null),
                        ln(aGap, "CREDIT", "3110", "500000", null, null)));
        post(eGap, aGap, LocalDate.of(2026, 5, 1), "NORMAL", "第1期売上",
                List.of(ln(aGap, "DEBIT", "1120", "100000", null, null),
                        ln(aGap, "CREDIT", "4110", "100000", "OUT_OF_SCOPE", null)));
        post(eGap, aGap, LocalDate.of(2027, 4, 10), "NORMAL", "第3期4月売上",
                List.of(ln(aGap, "DEBIT", "1120", "50000", null, null),
                        ln(aGap, "CREDIT", "4110", "50000", "OUT_OF_SCOPE", null)));
        TrialBalanceResponse gapMay = bookService.getTrialBalance(eGap, LocalDate.of(2027, 5, 1), LocalDate.of(2027, 5, 31), true);
        assertThat(gapMay.isProvisionalOpening()).isTrue();
        assertThat(gapMay.getRows().stream().filter(r -> "3130".equals(r.getAccountCode())).findFirst().orElseThrow().getOpeningCredit())
                .isEqualByComparingTo("100000");
        assertThat(yearEndService.getChecklist(eGap, gp3.getId()).getItems().stream()
                .filter(i -> "PREV_PERIOD_FINALIZED".equals(i.getCode())).findFirst().orElseThrow().getLevel())
                .isEqualTo("BLOCKER");
        FinalizePeriodRequest finG3 = new FinalizePeriodRequest();
        finG3.setLegalEntityId(eGap);
        finG3.setPeriodId(gp3.getId());
        assertThatThrownBy(() -> yearEndService.finalizeAndCarryForward(finG3))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("prevPeriodNotFinalized");
        assertThat(yearEndService.previewStatements(eGap, gp3.getId()).getValidation().getEquations().stream()
                .filter(e -> "EQ_PRIOR_CLOSING_EQUALS_OPENING".equals(e.getCode())).findFirst().orElseThrow().isValid())
                .isFalse();
        closeAllMonths(eGap, gp1);
        closingService.finalizePeriod(gp1.getId(), "第1期確定");
        closeAllMonths(eGap, gp3);
        yearEndService.finalizeAndCarryForward(finG3);
        assertThatThrownBy(() -> closingService.reopenPeriod(gp1.getId(), "逆順再開"))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("nextPeriodFinalizedCannotReopen");

        // 低5: 逆残高（例: 未払法人税等の借方残＝還付）は理由なしで409、理由付きで確定可
        Long eAbn = 9415L;
        GlPeriod pAbn = setupEntity(eAbn, "架空逆残高社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aAbn = acctMap(eAbn);
        post(eAbn, aAbn, LocalDate.of(2026, 4, 1), "OPENING", "資本金",
                List.of(ln(aAbn, "DEBIT", "1120", "500000", null, null),
                        ln(aAbn, "CREDIT", "3110", "500000", null, null)));
        post(eAbn, aAbn, LocalDate.of(2026, 6, 1), "NORMAL", "中間納税還付予定",
                List.of(ln(aAbn, "DEBIT", "2140", "20000", null, null),
                        ln(aAbn, "CREDIT", "1120", "20000", null, null)));
        var abnChk = yearEndService.getChecklist(eAbn, pAbn.getId()).getItems().stream()
                .filter(i -> "NO_ABNORMAL_BALANCE".equals(i.getCode())).findFirst().orElseThrow();
        assertThat(abnChk.isOk()).isFalse();
        assertThat(abnChk.getLevel()).isEqualTo("BLOCKER");
        assertThat(abnChk.isOverridable()).isTrue();
        closeAllMonths(eAbn, pAbn);
        FinalizePeriodRequest finAbnNo = new FinalizePeriodRequest();
        finAbnNo.setLegalEntityId(eAbn);
        finAbnNo.setPeriodId(pAbn.getId());
        assertThatThrownBy(() -> yearEndService.finalizeAndCarryForward(finAbnNo))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("checklistFailed");
        FinalizePeriodRequest finAbnOk = new FinalizePeriodRequest();
        finAbnOk.setLegalEntityId(eAbn);
        finAbnOk.setPeriodId(pAbn.getId());
        finAbnOk.setAbnormalBalanceOverrideReason("中間納税の還付予定のため");
        assertThat(yearEndService.finalizeAndCarryForward(finAbnOk).getStatementStatus()).isEqualTo("FINALIZED");
    }

    @Test
    void 第3回レビュー指摘_中1_中2_低1_低2_回帰テスト() {
        // 中1: 消費税精算・法人税等は確定後に訂正409、手動取消→再作成＆再確定が可能
        Long eRev = 9416L;
        GlPeriod pRev = setupEntity(eRev, "架空取消再作成社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aRev = acctMap(eRev);
        post(eRev, aRev, LocalDate.of(2026, 5, 1), "NORMAL", "課税売上",
                List.of(ln(aRev, "DEBIT", "1120", "1100000", null, null),
                        ln(aRev, "CREDIT", "4110", "1000000", "SALE_10", null),
                        ln(aRev, "CREDIT", "2180", "100000", null, null)));

        TaxSettlementDraftRequest tsReq = new TaxSettlementDraftRequest();
        tsReq.setLegalEntityId(eRev);
        tsReq.setPeriodId(pRev.getId());
        EntryView ts1 = entryService.postDraft(yearEndService.createTaxSettlementDraft(tsReq).getId());
        assertThat(ts1.getSourceType()).isEqualTo(GlEntryService.SRC_YEAR_END_TAX_SETTLEMENT);

        com.ses.dto.gl.GlJournalDtos.CorrectRequest corrTax = new com.ses.dto.gl.GlJournalDtos.CorrectRequest();
        corrTax.setReason("直接訂正試行");
        corrTax.setCorrectedDate(LocalDate.of(2027, 3, 31));
        corrTax.setCorrectedSummary("改変");
        corrTax.setCorrectedLines(List.of(
                ln(aRev, "DEBIT", "6240", "100", "OUT_OF_SCOPE", null),
                ln(aRev, "CREDIT", "1120", "100", null, null)));
        assertThatThrownBy(() -> entryService.correctEntry(ts1.getId(), corrTax))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("yearEndEntryReverseOnly");

        com.ses.dto.gl.GlJournalDtos.ReverseRequest revTax = new com.ses.dto.gl.GlJournalDtos.ReverseRequest();
        revTax.setReason("決算整理追加のため精算やり直し");
        entryService.reverseEntry(ts1.getId(), revTax);
        EntryView ts2 = entryService.postDraft(yearEndService.createTaxSettlementDraft(tsReq).getId());
        assertThat(ts2.getSourceType()).isEqualTo(GlEntryService.SRC_YEAR_END_TAX_SETTLEMENT);
        assertThat(yearEndService.getConsumptionTaxSummary(eRev, pRev.getId()).isMatchesLedgerTotals()).isTrue();

        IncomeTaxDraftRequest itReq = new IncomeTaxDraftRequest();
        itReq.setLegalEntityId(eRev);
        itReq.setPeriodId(pRev.getId());
        itReq.setTaxAmount(new BigDecimal("70000"));
        EntryView it1 = entryService.postDraft(yearEndService.createIncomeTaxDraft(itReq).getId());
        assertThat(it1.getSourceType()).isEqualTo(GlEntryService.SRC_YEAR_END_INCOME_TAX);
        assertThatThrownBy(() -> entryService.correctEntry(it1.getId(), corrTax))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("yearEndEntryReverseOnly");
        com.ses.dto.gl.GlJournalDtos.ReverseRequest revInc = new com.ses.dto.gl.GlJournalDtos.ReverseRequest();
        revInc.setReason("税額修正のため取消");
        entryService.reverseEntry(it1.getId(), revInc);
        itReq.setTaxAmount(new BigDecimal("80000"));
        EntryView it2 = entryService.postDraft(yearEndService.createIncomeTaxDraft(itReq).getId());
        assertThat(it2.getTotalDebit()).isEqualByComparingTo("80000");

        // 中2: 1135未収収益で未請求売上を計上しても自動仕訳稼働中の月締め・期確定を通過でき、
        //      1130貸倒れ等の業務売掛差は理由なしで409、理由付きで月締め・期確定ともに通過して履歴先頭に記録される
        Long eAr = 9417L;
        GlPeriod pAr = setupEntity(eAr, "架空未収収益社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aAr = acctMap(eAr);
        assertThat(aAr).containsKey("1135");
        assertThat(aAr.get("1135").getName()).isEqualTo("未収収益");

        jdbcTemplate.update("INSERT INTO m_customer (id, tenant_id, legal_entity_id, company_name, deleted_flag) "
                + "VALUES (941701, 'default', ?, '架空顧客AR', 0)", eAr);
        jdbcTemplate.update("INSERT INTO t_invoice (id, invoice_no, customer_id, legal_entity_id, billing_month, invoice_type, status, "
                + "issued_date, subtotal, tax, total, deleted_flag) "
                + "VALUES (941701, 'INV-941701', 941701, ?, '2026-04', 'NORMAL', '送付済', '2026-04-30', 100000, 10000, 110000, 0)", eAr);
        postAuto(eAr, aAr, LocalDate.of(2026, 4, 30), "INVOICE", 941701L, "INVOICE_SENT",
                List.of(ln(aAr, "DEBIT", "1130", "110000", null, "架空顧客AR"),
                        ln(aAr, "CREDIT", "4110", "100000", "SALE_10", "架空顧客AR"),
                        ln(aAr, "CREDIT", "2180", "10000", null, null)));
        // 未収収益(1135)での未請求売上計上は業務売掛残高に影響しない
        post(eAr, aAr, LocalDate.of(2026, 4, 30), "CLOSING_ADJ", "未請求売上",
                List.of(ln(aAr, "DEBIT", "1135", "50000", "OUT_OF_SCOPE", "架空顧客AR"),
                        ln(aAr, "CREDIT", "4110", "50000", "OUT_OF_SCOPE", "架空顧客AR")));
        assertThat(yearEndService.getChecklist(eAr, pAr.getId()).getItems().stream()
                .filter(i -> "BUSINESS_AR_MATCH".equals(i.getCode())).findFirst().orElseThrow().isOk()).isTrue();

        // 2026-05 に貸倒れで 1130 を直接減額 -> 業務売掛差が発生
        post(eAr, aAr, LocalDate.of(2026, 5, 10), "NORMAL", "貸倒損失",
                List.of(ln(aAr, "DEBIT", "7140", "10000", "OUT_OF_SCOPE", null),
                        ln(aAr, "CREDIT", "1130", "10000", null, "架空顧客AR")));
        MonthlyClosing bizMay = new MonthlyClosing();
        bizMay.setTenantId("default");
        bizMay.setWorkMonth("2026-05");
        bizMay.setConfirmedBy(1L);
        bizMay.setConfirmedAt(LocalDateTime.now());
        bizMay.setVersion(0);
        monthlyClosingMapper.insert(bizMay);
        MonthCloseRequest closeMayNoReason = new MonthCloseRequest();
        closeMayNoReason.setLegalEntityId(eAr);
        closeMayNoReason.setWorkMonth("2026-05");
        assertThatThrownBy(() -> closingService.closeMonth(closeMayNoReason))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("businessArMismatch");

        MonthCloseRequest closeMayOk = new MonthCloseRequest();
        closeMayOk.setLegalEntityId(eAr);
        closeMayOk.setWorkMonth("2026-05");
        closeMayOk.setReason("月次会計締め");
        closeMayOk.setBusinessArOverrideReason("貸倒損失を売掛金から直接減額");
        closingService.closeMonth(closeMayOk);
        assertThat(closingService.listEvents(eAr, pAr.getId()).stream()
                .filter(e -> "MONTH_CLOSE".equals(e.getEventType()) && "2026-05".equals(e.getWorkMonth()))
                .findFirst().orElseThrow().getReason())
                .startsWith("業務売掛差例外(差額 ¥10,000): 貸倒損失を売掛金から直接減額");

        // 残りの月も例外理由付きで締めて期確定検証
        YearMonth ymCur = YearMonth.from(pAr.getStartDate());
        YearMonth ymEnd = YearMonth.from(pAr.getEndDate());
        while (!ymCur.isAfter(ymEnd)) {
            String ym = ymCur.toString();
            if (!"2026-05".equals(ym)) {
                MonthlyClosing biz = new MonthlyClosing();
                biz.setTenantId("default");
                biz.setWorkMonth(ym);
                biz.setConfirmedBy(1L);
                biz.setConfirmedAt(LocalDateTime.now());
                biz.setVersion(0);
                monthlyClosingMapper.insert(biz);
                MonthCloseRequest mc = new MonthCloseRequest();
                mc.setLegalEntityId(eAr);
                mc.setWorkMonth(ym);
                if (ymCur.isAfter(YearMonth.of(2026, 5))) {
                    mc.setBusinessArOverrideReason("貸倒損失を売掛金から直接減額");
                }
                closingService.closeMonth(mc);
            }
            ymCur = ymCur.plusMonths(1);
        }
        var chkAr = yearEndService.getChecklist(eAr, pAr.getId()).getItems();
        assertThat(chkAr.stream().filter(i -> "SUBLEDGER_MATCH".equals(i.getCode())).findFirst().orElseThrow().isOk()).isTrue();
        var bizArItem = chkAr.stream().filter(i -> "BUSINESS_AR_MATCH".equals(i.getCode())).findFirst().orElseThrow();
        assertThat(bizArItem.isOk()).isFalse();
        assertThat(bizArItem.isOverridable()).isTrue();

        FinalizePeriodRequest finArNo = new FinalizePeriodRequest();
        finArNo.setLegalEntityId(eAr);
        finArNo.setPeriodId(pAr.getId());
        assertThatThrownBy(() -> yearEndService.finalizeAndCarryForward(finArNo))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("checklistFailed");
        FinalizePeriodRequest finArOk = new FinalizePeriodRequest();
        finArOk.setLegalEntityId(eAr);
        finArOk.setPeriodId(pAr.getId());
        finArOk.setReason("第1期決算確定");
        finArOk.setBusinessArOverrideReason("貸倒損失を売掛金から直接減額");
        assertThat(yearEndService.finalizeAndCarryForward(finArOk).getStatementStatus()).isEqualTo("FINALIZED");
        assertThat(closingService.listEvents(eAr, pAr.getId()).stream()
                .filter(e -> "PERIOD_FINALIZE".equals(e.getEventType()))
                .findFirst().orElseThrow().getReason())
                .startsWith("業務売掛差例外(差額 ¥10,000): 貸倒損失を売掛金から直接減額 / 第1期決算確定");

        // 低1: 取引先未設定残高が 2110=+100,000 と 2120=-100,000（合算0）でも打ち消し合わず BLOCKER
        Long eOffset = 9418L;
        GlPeriod pOffset = setupEntity(eOffset, "架空買掛打消社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aOff = acctMap(eOffset);
        post(eOffset, aOff, LocalDate.of(2026, 4, 1), "OPENING", "資本金",
                List.of(ln(aOff, "DEBIT", "1120", "500000", null, null),
                        ln(aOff, "CREDIT", "3110", "500000", null, null)));
        post(eOffset, aOff, LocalDate.of(2026, 5, 1), "NORMAL", "未設定打消テスト",
                List.of(ln(aOff, "DEBIT", "2120", "100000", null, null),
                        ln(aOff, "CREDIT", "2110", "100000", null, null)));
        var offItem = yearEndService.getChecklist(eOffset, pOffset.getId()).getItems().stream()
                .filter(i -> "SUBLEDGER_MATCH".equals(i.getCode())).findFirst().orElseThrow();
        assertThat(offItem.isOk()).isFalse();
        assertThat(offItem.getLevel()).isEqualTo("BLOCKER");
        assertThat(offItem.getDetail()).contains("2110").contains("2120");
        closeAllMonths(eOffset, pOffset);
        FinalizePeriodRequest finOff = new FinalizePeriodRequest();
        finOff.setLegalEntityId(eOffset);
        finOff.setPeriodId(pOffset.getId());
        finOff.setBusinessArOverrideReason("無視試行");
        finOff.setBankOverrideReason("無視試行");
        finOff.setAbnormalBalanceOverrideReason("無視試行");
        assertThatThrownBy(() -> yearEndService.finalizeAndCarryForward(finOff))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("checklistFailed");

        // 低2: 確定理由＋例外理由が500文字超の場合は切り捨てず400、収まる場合は例外理由が先頭に記録される
        Long eLen = 9419L;
        GlPeriod pLen = setupEntity(eLen, "架空理由長検証社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aLen = acctMap(eLen);
        post(eLen, aLen, LocalDate.of(2026, 4, 1), "OPENING", "資本金",
                List.of(ln(aLen, "DEBIT", "1120", "500000", null, null),
                        ln(aLen, "CREDIT", "3110", "500000", null, null)));
        post(eLen, aLen, LocalDate.of(2026, 6, 1), "NORMAL", "還付予定",
                List.of(ln(aLen, "DEBIT", "2140", "20000", null, null),
                        ln(aLen, "CREDIT", "1120", "20000", null, null)));
        closeAllMonths(eLen, pLen);
        FinalizePeriodRequest finTooLong = new FinalizePeriodRequest();
        finTooLong.setLegalEntityId(eLen);
        finTooLong.setPeriodId(pLen.getId());
        finTooLong.setReason("あ".repeat(450));
        finTooLong.setAbnormalBalanceOverrideReason("還付確認済".repeat(20));
        assertThatThrownBy(() -> yearEndService.finalizeAndCarryForward(finTooLong))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("reasonTooLong");
        FinalizePeriodRequest finOkLen = new FinalizePeriodRequest();
        finOkLen.setLegalEntityId(eLen);
        finOkLen.setPeriodId(pLen.getId());
        finOkLen.setReason("決算確定");
        finOkLen.setAbnormalBalanceOverrideReason("還付確認済");
        assertThat(yearEndService.finalizeAndCarryForward(finOkLen).getStatementStatus()).isEqualTo("FINALIZED");
        assertThat(closingService.listEvents(eLen, pLen.getId()).stream()
                .filter(e -> "PERIOD_FINALIZE".equals(e.getEventType()))
                .findFirst().orElseThrow().getReason())
                .startsWith("逆残高例外: 還付確認済 / 決算確定");
    }

    @Test
    void 第4回レビュー指摘_中1_低1_回帰テスト() {
        // 中1: 元の月が締まっている時は消費税精算・法人税等の手動取消を409で拒否し、
        //      月締め解除後は元日付（2027-03-31・priorMonthFlag=0）で取り消して再作成できる
        Long e4 = 9420L;
        GlPeriod p4 = setupEntity(e4, "架空締後取消社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> a4 = acctMap(e4);
        post(e4, a4, LocalDate.of(2026, 5, 1), "NORMAL", "課税売上",
                List.of(ln(a4, "DEBIT", "1120", "1100000", null, null),
                        ln(a4, "CREDIT", "4110", "1000000", "SALE_10", null),
                        ln(a4, "CREDIT", "2180", "100000", null, null)));
        TaxSettlementDraftRequest tsReq = new TaxSettlementDraftRequest();
        tsReq.setLegalEntityId(e4);
        tsReq.setPeriodId(p4.getId());
        EntryView ts1 = entryService.postDraft(yearEndService.createTaxSettlementDraft(tsReq).getId());
        IncomeTaxDraftRequest itReq = new IncomeTaxDraftRequest();
        itReq.setLegalEntityId(e4);
        itReq.setPeriodId(p4.getId());
        itReq.setTaxAmount(new BigDecimal("50000"));
        EntryView it1 = entryService.postDraft(yearEndService.createIncomeTaxDraft(itReq).getId());

        closeAllMonths(e4, p4);

        com.ses.dto.gl.GlJournalDtos.ReverseRequest revTax = new com.ses.dto.gl.GlJournalDtos.ReverseRequest();
        revTax.setReason("締後の消費税精算取消試行");
        revTax.setReversalDate(LocalDate.of(2027, 4, 1));
        assertThatThrownBy(() -> entryService.reverseEntry(ts1.getId(), revTax))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("yearEndReverseRequiresOpenMonth");

        com.ses.dto.gl.GlJournalDtos.ReverseRequest revInc = new com.ses.dto.gl.GlJournalDtos.ReverseRequest();
        revInc.setReason("締後の法人税等取消試行");
        revInc.setReversalDate(LocalDate.of(2027, 4, 1));
        assertThatThrownBy(() -> entryService.reverseEntry(it1.getId(), revInc))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("yearEndReverseRequiresOpenMonth");

        MonthReopenRequest reopen = new MonthReopenRequest();
        reopen.setLegalEntityId(e4);
        reopen.setWorkMonth("2027-03");
        reopen.setReason("決算整理仕訳のやり直し");
        closingService.reopenMonth(reopen);

        EntryView tsRev = entryService.reverseEntry(ts1.getId(), revTax);
        assertThat(tsRev.getTransactionDate()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(tsRev.getPriorMonthFlag()).isEqualTo(0);
        EntryView itRev = entryService.reverseEntry(it1.getId(), revInc);
        assertThat(itRev.getTransactionDate()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(itRev.getPriorMonthFlag()).isEqualTo(0);

        EntryView ts2 = entryService.postDraft(yearEndService.createTaxSettlementDraft(tsReq).getId());
        assertThat(ts2.getTransactionDate()).isEqualTo(LocalDate.of(2027, 3, 31));
        itReq.setTaxAmount(new BigDecimal("60000"));
        EntryView it2 = entryService.postDraft(yearEndService.createIncomeTaxDraft(itReq).getId());
        assertThat(it2.getTransactionDate()).isEqualTo(LocalDate.of(2027, 3, 31));
        assertThat(it2.getTotalDebit()).isEqualByComparingTo("60000");

        // 低1: 負の差額（業務売掛残高 < 会計売掛金）でも月締め・期確定の両履歴で符号付き差額が一致する
        Long eNeg = 9421L;
        GlPeriod pNeg = setupEntity(eNeg, "架空負差額社", "EXCLUSIVE", "COST_OF_SALES",
                LocalDate.of(2026, 4, 1), LocalDate.of(2027, 3, 31),
                LocalDate.of(2027, 4, 1), LocalDate.of(2028, 3, 31))[0];
        Map<String, AccountView> aNeg = acctMap(eNeg);
        jdbcTemplate.update("INSERT INTO m_customer (id, tenant_id, legal_entity_id, company_name, deleted_flag) "
                + "VALUES (942101, 'default', ?, '架空顧客NEG', 0)", eNeg);
        jdbcTemplate.update("INSERT INTO t_invoice (id, invoice_no, customer_id, legal_entity_id, billing_month, invoice_type, status, "
                + "issued_date, subtotal, tax, total, deleted_flag) "
                + "VALUES (942101, 'INV-942101', 942101, ?, '2026-04', 'NORMAL', '送付済', '2026-04-30', 100000, 10000, 110000, 0)", eNeg);
        postAuto(eNeg, aNeg, LocalDate.of(2026, 4, 30), "INVOICE", 942101L, "INVOICE_SENT",
                List.of(ln(aNeg, "DEBIT", "1130", "110000", null, "架空顧客NEG"),
                        ln(aNeg, "CREDIT", "4110", "100000", "SALE_10", "架空顧客NEG"),
                        ln(aNeg, "CREDIT", "2180", "10000", null, null)));
        post(eNeg, aNeg, LocalDate.of(2026, 5, 10), "NORMAL", "過大計上確認中",
                List.of(ln(aNeg, "DEBIT", "1130", "10000", null, "架空顧客NEG"),
                        ln(aNeg, "CREDIT", "4110", "10000", "OUT_OF_SCOPE", "架空顧客NEG")));
        YearMonth ym = YearMonth.from(pNeg.getStartDate());
        while (!ym.isAfter(YearMonth.from(pNeg.getEndDate()))) {
            Long existing = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month = ?",
                    Long.class, ym.toString());
            if (existing == null || existing == 0) {
                MonthlyClosing biz = new MonthlyClosing();
                biz.setTenantId("default");
                biz.setWorkMonth(ym.toString());
                biz.setConfirmedBy(1L);
                biz.setConfirmedAt(LocalDateTime.now());
                biz.setVersion(0);
                monthlyClosingMapper.insert(biz);
            }
            MonthCloseRequest mc = new MonthCloseRequest();
            mc.setLegalEntityId(eNeg);
            mc.setWorkMonth(ym.toString());
            if (!ym.isBefore(YearMonth.of(2026, 5))) {
                mc.setBusinessArOverrideReason("過大計上確認中");
            }
            closingService.closeMonth(mc);
            ym = ym.plusMonths(1);
        }
        assertThat(closingService.listEvents(eNeg, pNeg.getId()).stream()
                .filter(e -> "MONTH_CLOSE".equals(e.getEventType()) && "2026-05".equals(e.getWorkMonth()))
                .findFirst().orElseThrow().getReason())
                .startsWith("業務売掛差例外(差額 ¥-10,000): 過大計上確認中");
        FinalizePeriodRequest finNeg = new FinalizePeriodRequest();
        finNeg.setLegalEntityId(eNeg);
        finNeg.setPeriodId(pNeg.getId());
        finNeg.setReason("第1期決算確定");
        finNeg.setBusinessArOverrideReason("過大計上確認中");
        assertThat(yearEndService.finalizeAndCarryForward(finNeg).getStatementStatus()).isEqualTo("FINALIZED");
        assertThat(closingService.listEvents(eNeg, pNeg.getId()).stream()
                .filter(e -> "PERIOD_FINALIZE".equals(e.getEventType()))
                .findFirst().orElseThrow().getReason())
                .startsWith("業務売掛差例外(差額 ¥-10,000): 過大計上確認中 / 第1期決算確定");
    }

    private GlPeriod[] setupEntity(Long entityId, String name, String taxMethod, String outSec,
                                   LocalDate p1s, LocalDate p1e, LocalDate p2s, LocalDate p2e) {
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, ?, ?, '事業部', '2020-01-01', '有効', 0)", entityId, "GL-" + entityId, name);
        foundationService.saveSetting(settingReq(entityId, taxMethod, outSec, p1s));
        foundationService.initializeDefaultAccounts(entityId);
        PeriodSaveRequest r1 = new PeriodSaveRequest();
        r1.setLegalEntityId(entityId);
        r1.setPeriodNumber(1);
        r1.setName("第1期");
        r1.setStartDate(p1s);
        r1.setEndDate(p1e);
        GlPeriod p1 = foundationService.createPeriod(r1);
        PeriodSaveRequest r2 = new PeriodSaveRequest();
        r2.setLegalEntityId(entityId);
        r2.setPeriodNumber(2);
        r2.setName("第2期");
        r2.setStartDate(p2s);
        r2.setEndDate(p2e);
        GlPeriod p2 = foundationService.createPeriod(r2);
        return new GlPeriod[]{p1, p2};
    }

    private SettingSaveRequest settingReq(Long entityId, String taxMethod, String outSec, LocalDate start) {
        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(entityId);
        s.setEffectiveFrom(start);
        s.setBookkeepingStartDate(start);
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod(taxMethod);
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setOutsourcingDisplaySection(outSec);
        s.setNormalBusinessCycleMonths(2);
        return s;
    }

    private Map<String, AccountView> acctMap(Long entityId) {
        return foundationService.listAccounts(entityId, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
    }

    private void closeAllMonths(Long entityId, GlPeriod period) {
        YearMonth cur = YearMonth.from(period.getStartDate());
        YearMonth end = YearMonth.from(period.getEndDate());
        while (!cur.isAfter(end)) {
            String ym = cur.toString();
            Long existing = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM t_monthly_closing WHERE tenant_id = 'default' AND work_month = ?",
                    Long.class, ym);
            if (existing == null || existing == 0) {
                MonthlyClosing biz = new MonthlyClosing();
                biz.setTenantId("default");
                biz.setWorkMonth(ym);
                biz.setConfirmedBy(1L);
                biz.setConfirmedAt(LocalDateTime.now());
                biz.setVersion(0);
                monthlyClosingMapper.insert(biz);
            }
            MonthCloseRequest mc = new MonthCloseRequest();
            mc.setLegalEntityId(entityId);
            mc.setWorkMonth(ym);
            closingService.closeMonth(mc);
            cur = cur.plusMonths(1);
        }
    }

    private EntryView post(Long entityId, Map<String, AccountView> a, LocalDate date, String type, String summary, List<LineRequest> lines) {
        DraftSaveRequest r = new DraftSaveRequest();
        r.setLegalEntityId(entityId);
        r.setTransactionDate(date);
        r.setEntryType(type);
        r.setSummary(summary);
        r.setLines(lines);
        return entryService.postDirect(r);
    }

    private void postAuto(Long entityId, Map<String, AccountView> a, LocalDate date, String srcType, Long srcId, String evt, List<LineRequest> lines) {
        entryService.postAutoEntry(new GlEntryService.AutoEntryCommand(
                "default", entityId, date, "NORMAL", "自動テスト", srcType, srcId, evt, 0, null, lines, 1L, "管理者"));
    }

    private static LineRequest ln(Map<String, AccountView> a, String side, String code, String amt, String taxCode, String partner) {
        LineRequest l = new LineRequest();
        l.setSide(side);
        l.setAccountId(a.get(code).getId());
        l.setAmount(new BigDecimal(amt));
        l.setTaxCode(taxCode);
        l.setSubledgerName(partner);
        return l;
    }

    private static LineRequest lnWithTax(Map<String, AccountView> a, String side, String code, String amt, String taxCode, String taxAmt) {
        LineRequest l = ln(a, side, code, amt, taxCode, null);
        l.setTaxAmount(new BigDecimal(taxAmt));
        return l;
    }

    private static void loginAs(Long id, String role) {
        SysUser u = new SysUser();
        u.setId(id);
        u.setUsername("user" + id);
        u.setPassword("dummy");
        u.setRole(role);
        u.setStatus(1);
        LoginUser lu = new LoginUser(u,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_" + role)),
                "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(lu, null, lu.getAuthorities()));
    }
}
