package com.ses.service.gl;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.dto.gl.GlFixedAssetDtos.Beppyo16Row;
import com.ses.dto.gl.GlFixedAssetDtos.Beppyo16SummaryView;
import com.ses.dto.gl.GlFixedAssetDtos.BsReconciliationView;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralDraftRunResult;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralView;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationHistoryView;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationPreviewItem;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationRunRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DepreciationRunResult;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalRequest;
import com.ses.dto.gl.GlFixedAssetDtos.DisposalResult;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetSaveRequest;
import com.ses.dto.gl.GlFixedAssetDtos.FixedAssetView;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.EntryView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.dto.gl.GlJournalDtos.ReverseRequest;
import com.ses.entity.Asset;
import com.ses.entity.SysUser;
import com.ses.entity.gl.GlPeriod;
import com.ses.mapper.AssetMapper;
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
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** 固定資産台帳・減価償却・除売却・前払費用・繰延資産・別表16集計の H2 結合テスト（#1575）。 */
@SpringBootTest
@ActiveProfiles("test")
@TestPropertySource(properties = "app.general-ledger.enabled=true")
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
@Transactional
class GlFixedAssetH2IntegrationTest {

    @Autowired private GlFoundationService foundationService;
    @Autowired private GlFixedAssetService fixedAssetService;
    @Autowired private GlEntryService entryService;
    @Autowired private AssetMapper assetMapper;
    @Autowired private JdbcTemplate jdbcTemplate;

    private static final Long ENTITY_ID = 9301L;
    private Map<String, AccountView> accts;
    private GlPeriod p1;
    private GlPeriod p2;

    @BeforeEach
    void setup() {
        loginAdmin();
        jdbcTemplate.update(
                "INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                        + "VALUES (?, 'GL-FA1', '架空資産テスト株式会社', '事業部', '2020-01-01', '有効', 0)", ENTITY_ID);
        SettingSaveRequest s = new SettingSaveRequest();
        s.setLegalEntityId(ENTITY_ID);
        s.setEffectiveFrom(LocalDate.of(2026, 4, 1));
        s.setBookkeepingStartDate(LocalDate.of(2026, 4, 1));
        s.setTaxPayerType("TAXABLE");
        s.setTaxAccountingMethod("EXCLUSIVE");
        s.setTaxCalculationMethod("GENERAL");
        s.setTaxRoundingMode("DOWN");
        s.setDepreciationPostingFrequency("YEAR_END");
        s.setNormalBusinessCycleMonths(2);
        foundationService.saveSetting(s);
        foundationService.initializeDefaultAccounts(ENTITY_ID);
        accts = foundationService.listAccounts(ENTITY_ID, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));

        PeriodSaveRequest r1 = new PeriodSaveRequest();
        r1.setLegalEntityId(ENTITY_ID);
        r1.setPeriodNumber(1);
        r1.setName("第1期");
        r1.setStartDate(LocalDate.of(2026, 4, 1));
        r1.setEndDate(LocalDate.of(2027, 3, 31));
        p1 = foundationService.createPeriod(r1);

        PeriodSaveRequest r2 = new PeriodSaveRequest();
        r2.setLegalEntityId(ENTITY_ID);
        r2.setPeriodNumber(2);
        r2.setName("第2期");
        r2.setStartDate(LocalDate.of(2027, 4, 1));
        r2.setEndDate(LocalDate.of(2028, 3, 31));
        p2 = foundationService.createPeriod(r2);
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 固定資産の登録と償却と二重実行防止と取消再実行とBS照合と別表16と出力が通る() throws Exception {
        // m_asset 連携テスト用備品
        Asset mAsset = new Asset();
        mAsset.setAssetTag("AST-PC-9301");
        mAsset.setAssetName("架空ノートPC");
        mAsset.setCategory("PC");
        mAsset.setOwnerCompanyId(ENTITY_ID);
        mAsset.setStatus("IN_STOCK");
        mAsset.setPurchaseDate(LocalDate.of(2026, 4, 1));
        mAsset.setPurchasePrice(new BigDecimal("400000"));
        mAsset.setDeletedFlag(0);
        assetMapper.insert(mAsset);

        // 取得仕訳を記帳（工具器具備品400,000 + ソフトウェア500,000 + 創立費250,000 + 少額特例PC350,000 + 一括償却180,000）
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1210", "1120", "400000", "架空PC取得");
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1230", "1120", "500000", "架空ソフトウェア取得");
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1310", "1120", "250000", "架空創立費");
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1210", "1120", "350000", "少額特例PC取得");
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1210", "1120", "180000", "一括償却備品取得");

        // 1. 有形PC（4年 200%定率法、m_asset連携）
        FixedAssetView pc = fixedAssetService.createAsset(assetReq("FA-PC1", "架空ノートPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", mAsset.getId()));
        assertThat(pc.getMAssetTag()).isEqualTo("AST-PC-9301");
        assertThat(pc.getResidualValue()).isEqualByComparingTo("1");

        // 2. 無形ソフトウェア（5年 定額法 直接法）
        FixedAssetView sw = fixedAssetService.createAsset(assetReq("FA-SW1", "架空社内システム",
                "INTANGIBLE", "SOFTWARE", "500000", LocalDate.of(2026, 4, 1),
                "1230", null, "6250", "NORMAL", "STRAIGHT_LINE", 5, "DIRECT", null));
        assertThat(sw.getResidualValue()).isEqualByComparingTo("0");
        assertThat(sw.getPostingMode()).isEqualTo("DIRECT");

        // 3. 繰延資産（創立費・任意償却）
        FixedAssetView founding = fixedAssetService.createAsset(assetReq("FA-DEF1", "架空創立費",
                "DEFERRED", "FOUNDING_COST", "250000", LocalDate.of(2026, 4, 1),
                "1310", null, "7120", "DEFERRED_ARBITRARY", "ARBITRARY", 4, "DIRECT", null));
        assertThat(founding.getResidualValue()).isEqualByComparingTo("0");
        // #1888: 画面の既定の耐用年数（4）が来ても、繰延資産には残さない
        assertThat(founding.getUsefulLifeYears()).isNull();
        assertThat(founding.getDeferredAmortYears()).isEqualTo(5);

        // 4. 中小企業特例（350,000円 < 400,000円、2026-04-01以後）
        FixedAssetView sme = fixedAssetService.createAsset(assetReq("FA-SME1", "架空ワークステーション",
                "TANGIBLE", "TOOLS_EQUIPMENT", "350000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "SME_IMMEDIATE", "IMMEDIATE", null, "INDIRECT", null));
        assertThat(sme.getResidualValue()).isEqualByComparingTo("0");

        // 5. 一括償却資産（180,000円 < 200,000円）
        FixedAssetView lump = fixedAssetService.createAsset(assetReq("FA-LMP1", "架空モニター一式",
                "TANGIBLE", "TOOLS_EQUIPMENT", "180000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "LUMP_SUM_3Y", "LUMP_SUM_3Y", null, "INDIRECT", null));

        // 償却実行前は BS 照合が完全一致
        BsReconciliationView beforeRec = fixedAssetService.reconcileWithBalanceSheet(ENTITY_ID, p1.getId());
        assertThat(beforeRec.isAllMatched()).isTrue();
        assertThat(beforeRec.getTotalLedgerBookValue()).isEqualByComparingTo("1680000");

        // プレビュー & 実行（繰延資産は任意金額 100,000円指定）
        DepreciationRunRequest runReq = new DepreciationRunRequest();
        runReq.setLegalEntityId(ENTITY_ID);
        runReq.setPeriodId(p1.getId());
        runReq.setRunScope("YEAR_END");
        runReq.setCustomDeferredAmounts(Map.of(founding.getId(), new BigDecimal("100000")));
        List<DepreciationPreviewItem> preview = fixedAssetService.previewDepreciation(runReq);
        assertThat(preview).hasSize(5);

        DepreciationRunResult run1 = fixedAssetService.runDepreciation(runReq);
        assertThat(run1.getCreatedCount()).isEqualTo(5);
        assertThat(run1.getSkippedCount()).isZero();
        // PC: 200,000 + SW: 100,000 + 創立費: 100,000 + SME: 350,000 + 一括: 60,000 = 810,000
        assertThat(run1.getTotalDepreciationAmount()).isEqualByComparingTo("810000");

        // 2回目実行は全件スキップ（二重作成なし）
        DepreciationRunResult run2 = fixedAssetService.runDepreciation(runReq);
        assertThat(run2.getCreatedCount()).isZero();
        assertThat(run2.getSkippedCount()).isEqualTo(5);

        // 下書きをすべて確定
        for (Long draftId : run1.getCreatedDraftIds()) {
            entryService.postDraft(draftId);
        }

        // 償却確定後: 簿価・ステータス・編集拒否・削除拒否
        FixedAssetView pcAfter = fixedAssetService.getAsset(pc.getId());
        assertThat(pcAfter.getAccumulatedDepreciation()).isEqualByComparingTo("200000");
        assertThat(pcAfter.getCurrentBookValue()).isEqualByComparingTo("200000");
        assertThat(pcAfter.isHasPostedDepreciation()).isTrue();
        assertThat(fixedAssetService.getAsset(sme.getId()).getStatus()).isEqualTo("FULLY_DEPRECIATED");

        FixedAssetSaveRequest badEdit = assetReq("FA-PC1", "架空ノートPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "450000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", mAsset.getId());
        badEdit.setVersion(pcAfter.getVersion());
        assertThatThrownBy(() -> fixedAssetService.updateAsset(pc.getId(), badEdit))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("depreciatedCannotChangeCore");
        assertThatThrownBy(() -> fixedAssetService.deleteAsset(pc.getId()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("hasHistoryCannotDelete");

        // 償却後の BS 照合も一致
        BsReconciliationView afterRec = fixedAssetService.reconcileWithBalanceSheet(ENTITY_ID, p1.getId());
        assertThat(afterRec.isAllMatched()).isTrue();
        assertThat(afterRec.getTotalLedgerBookValue()).isEqualByComparingTo("870000");

        // 意図的にGLへ手仕訳を入れると BS 照合が不一致を検出
        postSimpleEntry(LocalDate.of(2026, 5, 1), "1210", "1120", "10000", "台帳外テスト");
        assertThat(fixedAssetService.reconcileWithBalanceSheet(ENTITY_ID, p1.getId()).isAllMatched()).isFalse();

        // 別表16集計（第1期・第2期期首簿価）
        Beppyo16SummaryView b1 = fixedAssetService.getBeppyo16Summary(ENTITY_ID, p1.getId());
        assertThat(b1.getSmePeriodCap()).isEqualByComparingTo("3000000");
        assertThat(b1.getSmeUsedInPeriod()).isEqualByComparingTo("350000");
        assertThat(b1.getSmeRemainingCap()).isEqualByComparingTo("2650000");
        Beppyo16Row dbRowP1 = b1.getGroups().stream().filter(g -> "16_2_DB".equals(g.getGroupKey())).findFirst().orElseThrow();
        assertThat(dbRowP1.getDepreciationAmountTotal()).isEqualByComparingTo("200000");

        // 第2期の期首簿価は第1期末簿価（PC=200,000）を引き継ぐ
        Beppyo16SummaryView b2 = fixedAssetService.getBeppyo16Summary(ENTITY_ID, p2.getId());
        Beppyo16Row dbRowP2 = b2.getGroups().stream().filter(g -> "16_2_DB".equals(g.getGroupKey())).findFirst().orElseThrow();
        assertThat(dbRowP2.getOpeningBookValueTotal()).isEqualByComparingTo("200000");

        // SME償却仕訳の取消 -> 履歴REVERSED & 資産ACTIVE復帰 & 再実行成功
        List<DepreciationHistoryView> histories = fixedAssetService.listDepreciationHistory(ENTITY_ID, p1.getId());
        DepreciationHistoryView smeHist = histories.stream()
                .filter(h -> h.getFixedAssetId().equals(sme.getId())).findFirst().orElseThrow();
        // 画面表示用に内部IDでなく仕訳番号も返す
        assertThat(smeHist.getEntryNumber()).isNotNull()
                .isEqualTo(entryService.getEntry(smeHist.getEntryId()).getEntryNumber());
        ReverseRequest rev = new ReverseRequest();
        rev.setReason("償却取消テスト");
        entryService.reverseEntry(smeHist.getEntryId(), rev);
        assertThat(fixedAssetService.getAsset(sme.getId()).getStatus()).isEqualTo("ACTIVE");
        assertThat(fixedAssetService.getAsset(sme.getId()).getCurrentBookValue()).isEqualByComparingTo("350000");

        DepreciationRunResult rerunSme = fixedAssetService.runDepreciation(runReq);
        assertThat(rerunSme.getCreatedCount()).isEqualTo(1);
        assertThat(rerunSme.getTotalDepreciationAmount()).isEqualByComparingTo("350000");

        // CSV (UTF-8 / Shift-JIS) と PDF 出力
        ByteArrayOutputStream utf8Csv = new ByteArrayOutputStream();
        fixedAssetService.writeFixedAssetCsv(ENTITY_ID, p1.getId(), "utf8", utf8Csv);
        assertThat(utf8Csv.toString(StandardCharsets.UTF_8)).contains("FA-PC1").contains("架空ノートPC");

        ByteArrayOutputStream sjisCsv = new ByteArrayOutputStream();
        fixedAssetService.writeFixedAssetCsv(ENTITY_ID, p1.getId(), "sjis", sjisCsv);
        assertThat(sjisCsv.toString(Charset.forName("MS932"))).contains("FA-PC1").contains("架空ノートPC");

        byte[] pdf = fixedAssetService.buildFixedAssetPdf(ENTITY_ID, p1.getId());
        assertThat(pdf.length).isGreaterThan(1000);
        // #1884: 内部の記号ではなく画面と同じ名前を出し、ページ番号を付ける
        assertThat(utf8Csv.toString(StandardCharsets.UTF_8)).contains("工具器具備品")
                .doesNotContain("TANGIBLE").doesNotContain("TOOLS_EQUIPMENT").doesNotContain("DECLINING_BALANCE")
                .containsPattern("FA-DEF1.*,繰延任意,任意償却,5,")
                .doesNotContain("ACTIVE").doesNotContain("SMALL_SME").doesNotContain("NORMAL").doesNotContain("gl.fa");
        com.lowagie.text.pdf.PdfReader reader = new com.lowagie.text.pdf.PdfReader(pdf);
        String pdfText = new com.lowagie.text.pdf.parser.PdfTextExtractor(reader).getTextFromPage(1);
        assertThat(pdfText).contains("Page 1").doesNotContain("TANGIBLE").doesNotContain("ACTIVE")
                .doesNotContain("DECLINING_BALANCE");
        assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }

    @Test
    void 資産の編集nullクリアと期中除売却と下書き削除と取消と再実行と0円除却が正しく動く() {
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1210", "1120", "400000", "売却対象PC取得");
        FixedAssetView pc = fixedAssetService.createAsset(assetReq("FA-SALE1", "売却テストPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));
        // 設置場所と備考を設定 → 空(null)で更新してクリアされることを確認（not_null回帰防止）
        FixedAssetSaveRequest edit1 = assetReq("FA-SALE1", "売却テストPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        edit1.setLocation("東京本社");
        edit1.setNote("初期メモ");
        edit1.setVersion(pc.getVersion());
        FixedAssetView afterEdit1 = fixedAssetService.updateAsset(pc.getId(), edit1);
        assertThat(afterEdit1.getLocation()).isEqualTo("東京本社");

        FixedAssetSaveRequest editClear = assetReq("FA-SALE1", "売却テストPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        editClear.setLocation(null);
        editClear.setNote(null);
        editClear.setVersion(afterEdit1.getVersion());
        FixedAssetView cleared = fixedAssetService.updateAsset(pc.getId(), editClear);
        assertThat(cleared.getLocation()).isNull();
        assertThat(cleared.getNote()).isNull();

        // 期中売却（2026-09-30 -> 6か月償却=100,000, 簿価=300,000, 売却税抜=350,000, 税=35,000, 売却益=50,000）
        DisposalRequest saleReq = new DisposalRequest();
        saleReq.setDisposalType("SALE");
        saleReq.setDisposalDate(LocalDate.of(2026, 9, 30));
        saleReq.setSalePriceExclTax(new BigDecimal("350000"));
        saleReq.setSaleTaxCode("SALE_10");
        DisposalResult d1 = fixedAssetService.disposeAsset(pc.getId(), saleReq);
        assertThat(d1.getMidPeriodDepreciation()).isEqualByComparingTo("100000");
        assertThat(d1.getBookValueAtDisposal()).isEqualByComparingTo("300000");
        assertThat(d1.getSaleTaxAmount()).isEqualByComparingTo("35000");
        assertThat(d1.getGainOrLoss()).isEqualByComparingTo("50000");

        // 下書き削除して再売却（uk_fa_depr_once 衝突なし）
        entryService.deleteDraft(d1.getDepreciationDraftId());
        entryService.deleteDraft(d1.getDisposalDraftId());
        DisposalResult d2 = fixedAssetService.disposeAsset(pc.getId(), saleReq);
        assertThat(d2.getDisposalDraftId()).isNotNull();

        // 期中償却→売却仕訳の順で確定
        entryService.postDraft(d2.getDepreciationDraftId());
        EntryView saleEntry = entryService.postDraft(d2.getDisposalDraftId());
        FixedAssetView sold = fixedAssetService.getAsset(pc.getId());
        assertThat(sold.getStatus()).isEqualTo("SOLD");
        assertThat(sold.getCurrentBookValue()).isEqualByComparingTo("0");

        // 資産本体行は OUT_OF_SCOPE、2180行は35,000円であること（取得価額に誤課税されない）
        assertThat(saleEntry.getLines().stream()
                .filter(l -> "1210".equals(l.getAccountCode()))
                .findFirst().orElseThrow().getTaxCode()).isEqualTo("OUT_OF_SCOPE");
        assertThat(saleEntry.getLines().stream()
                .filter(l -> "2180".equals(l.getAccountCode()))
                .findFirst().orElseThrow().getAmount()).isEqualByComparingTo("35000");

        // 売却仕訳の取消 -> ACTIVE に戻り売却情報がクリアされること
        ReverseRequest rev = new ReverseRequest();
        rev.setReason("売却取消");
        entryService.reverseEntry(saleEntry.getId(), rev);
        FixedAssetView restored = fixedAssetService.getAsset(pc.getId());
        assertThat(restored.getStatus()).isEqualTo("ACTIVE");
        assertThat(restored.getDisposalDate()).isNull();
        assertThat(restored.getSalePriceExclTax()).isNull();
        assertThat(restored.getSaleTaxAmount()).isNull();

        // 直接法・簿価0円の除却（0円仕訳を作らず RETIRED 更新。少額費用化は10万円未満）
        FixedAssetView sw = fixedAssetService.createAsset(assetReq("FA-ZERO", "償却済ソフト",
                "INTANGIBLE", "SOFTWARE", "99999", LocalDate.of(2026, 4, 1),
                "1230", null, "6250", "EXPENSE", "IMMEDIATE", null, "DIRECT", null));
        DepreciationRunRequest runSw = new DepreciationRunRequest();
        runSw.setLegalEntityId(ENTITY_ID);
        runSw.setPeriodId(p1.getId());
        DepreciationRunResult rr = fixedAssetService.runDepreciation(runSw);
        for (Long did : rr.getCreatedDraftIds()) {
            entryService.postDraft(did);
        }
        DisposalRequest retReq = new DisposalRequest();
        retReq.setDisposalType("RETIREMENT");
        retReq.setDisposalDate(LocalDate.of(2027, 3, 31));
        DisposalResult retRes = fixedAssetService.disposeAsset(sw.getId(), retReq);
        assertThat(retRes.getDisposalDraftId()).isNull();
        assertThat(fixedAssetService.getAsset(sw.getId()).getStatus()).isEqualTo("RETIRED");
    }

    @Test
    void 月次見積と期末調整および前払費用スケジュールと短期前払継続性警告が機能する() {
        FixedAssetView pc = fixedAssetService.createAsset(assetReq("FA-MON1", "月次償却PC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));

        // 2026-04 月次見積: 200,000 / 12 = 16,666円
        DepreciationRunRequest mReq = new DepreciationRunRequest();
        mReq.setLegalEntityId(ENTITY_ID);
        mReq.setPeriodId(p1.getId());
        mReq.setRunScope("MONTHLY");
        mReq.setTargetMonth("2026-04");
        DepreciationRunResult mRes = fixedAssetService.runDepreciation(mReq);
        assertThat(mRes.getTotalDepreciationAmount()).isEqualByComparingTo("16666");
        entryService.postDraft(mRes.getCreatedDraftIds().get(0));

        // 期末調整: 200,000 - 16,666 = 183,334円
        DepreciationRunRequest yReq = new DepreciationRunRequest();
        yReq.setLegalEntityId(ENTITY_ID);
        yReq.setPeriodId(p1.getId());
        yReq.setRunScope("YEAR_END");
        DepreciationRunResult yRes = fixedAssetService.runDepreciation(yReq);
        assertThat(yRes.getTotalDepreciationAmount()).isEqualByComparingTo("183334");
        entryService.postDraft(yRes.getCreatedDraftIds().get(0));
        assertThat(fixedAssetService.getAsset(pc.getId()).getAccumulatedDepreciation()).isEqualByComparingTo("200000");

        // 前払費用 12か月 100,000円（最終月残高0）
        DeferralSaveRequest defReq = new DeferralSaveRequest();
        defReq.setLegalEntityId(ENTITY_ID);
        defReq.setName("架空保険料");
        defReq.setPrepaidAccountId(accts.get("1140").getId());
        defReq.setExpenseAccountId(accts.get("6230").getId());
        defReq.setTotalAmount(new BigDecimal("100000"));
        defReq.setStartMonth("2026-04");
        defReq.setEndMonth("2027-03");
        defReq.setPaymentDate(LocalDate.of(2026, 4, 1));
        defReq.setShortTermExpenseFlag(0);
        defReq.setContractGroupKey("INS-GRP-1");
        DeferralView def = fixedAssetService.createDeferral(defReq);
        assertThat(def.getLines()).hasSize(12);
        assertThat(def.getLines().get(11).getRemainingAfter()).isEqualByComparingTo("0");
        assertThat(def.getConsistencyWarningNote()).isNull();

        // 月次振替下書き作成（2回目スキップ）→ 確定 → 取消で PLANNED 復帰
        DeferralDraftRunResult g1 = fixedAssetService.generateDeferralDrafts(ENTITY_ID, "2026-04");
        assertThat(g1.getCreatedCount()).isEqualTo(1);
        DeferralDraftRunResult g2 = fixedAssetService.generateDeferralDrafts(ENTITY_ID, "2026-04");
        assertThat(g2.getCreatedCount()).isZero();
        assertThat(g2.getSkippedCount()).isEqualTo(1);

        EntryView posted = entryService.postDraft(g1.getCreatedDraftIds().get(0));
        DeferralView afterPost = fixedAssetService.listDeferrals(ENTITY_ID).get(0);
        assertThat(afterPost.getLines().get(0).getStatus()).isEqualTo("POSTED");
        // 画面表示用に内部IDでなく仕訳番号も返す（遷移用IDは残る）
        assertThat(afterPost.getLines().get(0).getEntryId()).isEqualTo(posted.getId());
        assertThat(afterPost.getLines().get(0).getEntryNumber()).isEqualTo(posted.getEntryNumber());
        assertThat(afterPost.getRemainingBalance()).isEqualByComparingTo("91667");

        ReverseRequest rev = new ReverseRequest();
        rev.setReason("振替取消");
        entryService.reverseEntry(posted.getId(), rev);
        DeferralView afterRev = fixedAssetService.listDeferrals(ENTITY_ID).get(0);
        assertThat(afterRev.getLines().get(0).getStatus()).isEqualTo("PLANNED");
        assertThat(afterRev.getRemainingBalance()).isEqualByComparingTo("100000");

        // 同一契約グループで短期前払一括損金へ変更 -> 継続性注意警告
        DeferralSaveRequest shortReq = new DeferralSaveRequest();
        shortReq.setLegalEntityId(ENTITY_ID);
        shortReq.setName("架空保険料（翌期）");
        shortReq.setPrepaidAccountId(accts.get("1140").getId());
        shortReq.setExpenseAccountId(accts.get("6230").getId());
        shortReq.setTotalAmount(new BigDecimal("100000"));
        shortReq.setStartMonth("2027-04");
        shortReq.setEndMonth("2028-03");
        shortReq.setShortTermExpenseFlag(1);
        shortReq.setContractGroupKey("INS-GRP-1");
        DeferralView shortDef = fixedAssetService.createDeferral(shortReq);
        assertThat(shortDef.getConsistencyWarningNote()).isNotBlank().contains("No.5380");
    }

    @Test
    void レビュー指摘_高5_高6_中1_中2_中4_中6_低_回帰テスト() {
        // 第3期を追加（一括償却3年検証用）
        PeriodSaveRequest r3 = new PeriodSaveRequest();
        r3.setLegalEntityId(ENTITY_ID);
        r3.setPeriodNumber(3);
        r3.setName("第3期");
        r3.setStartDate(LocalDate.of(2028, 4, 1));
        r3.setEndDate(LocalDate.of(2029, 3, 31));
        GlPeriod p3 = foundationService.createPeriod(r3);

        // 高5: 未確定の月次下書きがあると期末一括はスキップされ除売却は409、期末確定後は月次スキップ＆除売却409
        FixedAssetView pc = fixedAssetService.createAsset(assetReq("FA-RV1", "レビューPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));

        DepreciationRunRequest mReq = new DepreciationRunRequest();
        mReq.setLegalEntityId(ENTITY_ID);
        mReq.setPeriodId(p1.getId());
        mReq.setRunScope("MONTHLY");
        mReq.setTargetMonth("2026-04");
        DepreciationRunResult mDraftRes = fixedAssetService.runDepreciation(mReq);
        assertThat(mDraftRes.getCreatedCount()).isEqualTo(1);
        Long mDraftId = mDraftRes.getCreatedDraftIds().get(0);

        // 中6: DRAFT償却だけでも主要項目変更（assetKind/acquisitionDate/accumDeprAccountId/expenseAccountId/residualValue/postingMode）は409
        FixedAssetSaveRequest draftEdit = assetReq("FA-RV1", "レビューPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 3, 31),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        draftEdit.setInServiceDate(LocalDate.of(2026, 4, 1));
        draftEdit.setVersion(pc.getVersion());
        assertThatThrownBy(() -> fixedAssetService.updateAsset(pc.getId(), draftEdit))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("depreciatedCannotChangeCore");
        FixedAssetSaveRequest draftEditExp = assetReq("FA-RV1", "レビューPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "7120", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        draftEditExp.setVersion(pc.getVersion());
        assertThatThrownBy(() -> fixedAssetService.updateAsset(pc.getId(), draftEditExp))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("depreciatedCannotChangeCore");

        // 中4: 連携下書きの直接編集は409
        DraftSaveRequest editDraftReq = new DraftSaveRequest();
        editDraftReq.setLegalEntityId(ENTITY_ID);
        editDraftReq.setTransactionDate(LocalDate.of(2026, 4, 30));
        editDraftReq.setEntryType("NORMAL");
        editDraftReq.setSummary("改ざん");
        editDraftReq.setLines(List.of(
                simpleLine("DEBIT", "6250", "99999"),
                simpleLine("CREDIT", "1219", "99999")));
        assertThatThrownBy(() -> entryService.updateDraft(mDraftId, editDraftReq))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("linkedDraftCannotEdit");

        // 高5: 月次下書き存在中は期末一括がスキップされ、除売却は409
        DepreciationRunRequest yReq = new DepreciationRunRequest();
        yReq.setLegalEntityId(ENTITY_ID);
        yReq.setPeriodId(p1.getId());
        yReq.setRunScope("YEAR_END");
        assertThat(fixedAssetService.runDepreciation(yReq).getCreatedCount()).isZero();
        DisposalRequest disp = new DisposalRequest();
        disp.setDisposalType("RETIREMENT");
        disp.setDisposalDate(LocalDate.of(2026, 9, 30));
        assertThatThrownBy(() -> fixedAssetService.disposeAsset(pc.getId(), disp))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("pendingDraftExists");

        // 月次下書きを確定→期末一括下書き作成中は除売却409→期末一括確定後は翌月月次スキップ＆除売却409
        entryService.postDraft(mDraftId);
        DepreciationRunResult yRes = fixedAssetService.runDepreciation(yReq);
        assertThat(yRes.getCreatedCount()).isEqualTo(1);
        assertThatThrownBy(() -> fixedAssetService.disposeAsset(pc.getId(), disp))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("pendingDraftExists");
        entryService.postDraft(yRes.getCreatedDraftIds().get(0));

        DepreciationRunRequest mMay = new DepreciationRunRequest();
        mMay.setLegalEntityId(ENTITY_ID);
        mMay.setPeriodId(p1.getId());
        mMay.setRunScope("MONTHLY");
        mMay.setTargetMonth("2026-05");
        assertThat(fixedAssetService.runDepreciation(mMay).getCreatedCount()).isZero();
        assertThatThrownBy(() -> fixedAssetService.disposeAsset(pc.getId(), disp))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("yearEndDeprAlreadyPosted");

        // 高6: 一括償却資産150,000円（1年目に月次見積+期末一括の2行あっても、3年間で 50,000/50,000/50,000）
        FixedAssetView lump = fixedAssetService.createAsset(assetReq("FA-LMP3", "一括3年テスト",
                "TANGIBLE", "TOOLS_EQUIPMENT", "150000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "LUMP_SUM_3Y", "LUMP_SUM_3Y", null, "DIRECT", null));
        // pc は p1 の期末一括が確定済のためスキップされ、lump のみ月次見積が1件作成される
        DepreciationRunResult lm1 = fixedAssetService.runDepreciation(mReq);
        assertThat(lm1.getCreatedCount()).isEqualTo(1);
        assertThat(lm1.getItems().get(0).getFixedAssetId()).isEqualTo(lump.getId());
        entryService.postDraft(lm1.getItems().get(0).getDraftId());
        // 期末一括 -> 合計50,000（月次見積+期末一括の2行あっても翌年以降は月数を期間単位で加算）
        DepreciationRunResult ly1 = fixedAssetService.runDepreciation(yReq);
        Long ly1Draft = ly1.getItems().stream()
                .filter(i -> i.getFixedAssetId().equals(lump.getId())).findFirst().orElseThrow().getDraftId();
        entryService.postDraft(ly1Draft);
        assertThat(fixedAssetService.getAsset(lump.getId()).getAccumulatedDepreciation()).isEqualByComparingTo("50000");

        DepreciationRunRequest y2 = new DepreciationRunRequest();
        y2.setLegalEntityId(ENTITY_ID);
        y2.setPeriodId(p2.getId());
        y2.setRunScope("YEAR_END");
        DepreciationRunResult ly2 = fixedAssetService.runDepreciation(y2);
        DepreciationHistoryView l2Item = ly2.getItems().stream()
                .filter(i -> i.getFixedAssetId().equals(lump.getId())).findFirst().orElseThrow();
        assertThat(l2Item.getDepreciationAmount()).isEqualByComparingTo("50000");
        entryService.postDraft(l2Item.getDraftId());

        DepreciationRunRequest y3 = new DepreciationRunRequest();
        y3.setLegalEntityId(ENTITY_ID);
        y3.setPeriodId(p3.getId());
        y3.setRunScope("YEAR_END");
        DepreciationRunResult ly3 = fixedAssetService.runDepreciation(y3);
        DepreciationHistoryView l3Item = ly3.getItems().stream()
                .filter(i -> i.getFixedAssetId().equals(lump.getId())).findFirst().orElseThrow();
        assertThat(l3Item.getDepreciationAmount()).isEqualByComparingTo("50000");
        assertThat(l3Item.getClosingBookValue()).isEqualByComparingTo("0");
        entryService.postDraft(l3Item.getDraftId());

        // 中1: REVERSEDでないDISPOSAL記録が存在すると上書きせず409
        FixedAssetView dTest = fixedAssetService.createAsset(assetReq("FA-MD1", "除却競合テスト",
                "TANGIBLE", "TOOLS_EQUIPMENT", "100000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));
        DisposalRequest dispOk = new DisposalRequest();
        dispOk.setDisposalType("RETIREMENT");
        dispOk.setDisposalDate(LocalDate.of(2026, 9, 30));
        DisposalResult dr1 = fixedAssetService.disposeAsset(dTest.getId(), dispOk);
        // 擬似的にdisposal_draft_idのみ外れた状態でPOSTEDなDISPOSAL償却行が残る状況を再現
        entryService.postDraft(dr1.getDepreciationDraftId());
        jdbcTemplate.update("UPDATE t_fixed_asset SET disposal_draft_id = NULL, disposal_entry_id = NULL, status = 'ACTIVE' WHERE id = ?", dTest.getId());
        assertThatThrownBy(() -> fixedAssetService.disposeAsset(dTest.getId(), dispOk))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("disposalDeprAlreadyExists");

        // 中2: 直接法・期中償却で簿価0円になる除却は下書き確定まで ACTIVE のまま、確定で RETIRED
        FixedAssetView dirZero = fixedAssetService.createAsset(assetReq("FA-MD2", "直接0円除却テスト",
                "INTANGIBLE", "SOFTWARE", "80000", LocalDate.of(2026, 4, 1),
                "1230", null, "6250", "EXPENSE", "IMMEDIATE", null, "DIRECT", null));
        DisposalRequest dirRet = new DisposalRequest();
        dirRet.setDisposalType("RETIREMENT");
        dirRet.setDisposalDate(LocalDate.of(2026, 9, 30));
        DisposalResult dzRes = fixedAssetService.disposeAsset(dirZero.getId(), dirRet);
        assertThat(dzRes.getDepreciationDraftId()).isNotNull();
        assertThat(dzRes.getDisposalDraftId()).isEqualTo(dzRes.getDepreciationDraftId());
        assertThat(fixedAssetService.getAsset(dirZero.getId()).getStatus()).isEqualTo("ACTIVE");
        entryService.postDraft(dzRes.getDepreciationDraftId());
        assertThat(fixedAssetService.getAsset(dirZero.getId()).getStatus()).isEqualTo("RETIRED");

        // 低: updateDeferral の全項目更新・再生成・nullクリアと、DRAFT/POSTED明細あり時の変更拒否
        DeferralSaveRequest defReq = new DeferralSaveRequest();
        defReq.setLegalEntityId(ENTITY_ID);
        defReq.setName("初期保険");
        defReq.setPrepaidAccountId(accts.get("1140").getId());
        defReq.setExpenseAccountId(accts.get("6230").getId());
        defReq.setTotalAmount(new BigDecimal("120000"));
        defReq.setStartMonth("2026-04");
        defReq.setEndMonth("2027-03");
        defReq.setPaymentDate(LocalDate.of(2026, 4, 1));
        defReq.setContractGroupKey("GRP-UPD");
        defReq.setNote("メモ");
        defReq.setShortTermExpenseFlag(0);
        DeferralView def = fixedAssetService.createDeferral(defReq);
        assertThat(def.getLines()).hasSize(12);

        DeferralSaveRequest defUpd = new DeferralSaveRequest();
        defUpd.setLegalEntityId(ENTITY_ID);
        defUpd.setName("更新保険");
        defUpd.setPrepaidAccountId(accts.get("1140").getId());
        defUpd.setExpenseAccountId(accts.get("6230").getId());
        defUpd.setTotalAmount(new BigDecimal("60000"));
        defUpd.setStartMonth("2026-04");
        defUpd.setEndMonth("2026-09");
        defUpd.setPaymentDate(null);
        defUpd.setContractGroupKey(null);
        defUpd.setNote(null);
        defUpd.setShortTermExpenseFlag(0);
        defUpd.setVersion(def.getVersion());
        DeferralView updatedDef = fixedAssetService.updateDeferral(def.getId(), defUpd);
        assertThat(updatedDef.getLines()).hasSize(6);
        assertThat(updatedDef.getTotalAmount()).isEqualByComparingTo("60000");
        assertThat(updatedDef.getPaymentDate()).isNull();
        assertThat(updatedDef.getContractGroupKey()).isNull();
        assertThat(updatedDef.getNote()).isNull();

        // 振替下書き作成後は中核項目の変更を409で拒否
        fixedAssetService.generateDeferralDrafts(ENTITY_ID, "2026-04");
        DeferralSaveRequest defBlocked = new DeferralSaveRequest();
        defBlocked.setLegalEntityId(ENTITY_ID);
        defBlocked.setName("更新保険");
        defBlocked.setPrepaidAccountId(accts.get("1140").getId());
        defBlocked.setExpenseAccountId(accts.get("6230").getId());
        defBlocked.setTotalAmount(new BigDecimal("90000"));
        defBlocked.setStartMonth("2026-04");
        defBlocked.setEndMonth("2026-09");
        defBlocked.setShortTermExpenseFlag(0);
        defBlocked.setVersion(updatedDef.getVersion());
        assertThatThrownBy(() -> fixedAssetService.updateDeferral(updatedDef.getId(), defBlocked))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("hasActiveLinesCannotChangeCore");
    }

    @Test
    void 連携下書きの金額改ざんは確定時に409で拒否される() {
        FixedAssetView pc = fixedAssetService.createAsset(assetReq("FA-TAMP1", "改ざん検証PC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));
        DepreciationRunRequest mReq = new DepreciationRunRequest();
        mReq.setLegalEntityId(ENTITY_ID);
        mReq.setPeriodId(p1.getId());
        mReq.setRunScope("MONTHLY");
        mReq.setTargetMonth("2026-04");
        DepreciationRunResult mDraftRes = fixedAssetService.runDepreciation(mReq);
        Long mDraftId = mDraftRes.getCreatedDraftIds().get(0);
        jdbcTemplate.update("UPDATE t_gl_draft_line SET amount = 99999 WHERE draft_id = ?", mDraftId);
        assertThatThrownBy(() -> entryService.postDraft(mDraftId))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("linkedDraftAmountMismatch");
    }

    @Test
    void 第2回レビュー指摘_中1_低2_低3_低7_回帰テスト() {
        // 中1: 1210と1220が共に間接法で1219を共有していても累計額を二重控除せず一致する
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1210", "1120", "400000", "備品取得");
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1220", "1120", "150000", "一括償却資産取得");
        FixedAssetView pc = fixedAssetService.createAsset(assetReq("FA-SH1", "共有累計PC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));
        FixedAssetView lump = fixedAssetService.createAsset(assetReq("FA-SH2", "共有累計一括",
                "TANGIBLE", "TOOLS_EQUIPMENT", "150000", LocalDate.of(2026, 4, 1),
                "1220", "1219", "6250", "LUMP_SUM_3Y", "LUMP_SUM_3Y", null, "INDIRECT", null));
        // DIRECT 登録時に累計額科目を渡しても null に正規化される
        FixedAssetView dirNorm = fixedAssetService.createAsset(assetReq("FA-DIRN", "直接法正規化",
                "INTANGIBLE", "SOFTWARE", "120000", LocalDate.of(2026, 4, 1),
                "1230", "1219", "6250", "NORMAL", "STRAIGHT_LINE", 5, "DIRECT", null));
        assertThat(dirNorm.getAccumDeprAccountId()).isNull();
        postSimpleEntry(LocalDate.of(2026, 4, 1), "1230", "1120", "120000", "ソフト取得");

        DepreciationRunRequest y1 = new DepreciationRunRequest();
        y1.setLegalEntityId(ENTITY_ID);
        y1.setPeriodId(p1.getId());
        y1.setRunScope("YEAR_END");
        DepreciationRunResult y1Res = fixedAssetService.runDepreciation(y1);
        for (Long did : y1Res.getCreatedDraftIds()) {
            entryService.postDraft(did);
        }

        // 低7: subledger_type='NONE' の固定資産区分科目（土地1250）に残高があっても誤不一致にならない
        jdbcTemplate.update("INSERT INTO m_gl_account (tenant_id, legal_entity_id, code, name, name_kana, category, "
                + "display_section, normal_balance, subledger_type, default_tax_code, valid_from, sort_order, enabled, version) "
                + "VALUES ('default', ?, '1250', '土地', 'トチ', 'ASSET', 'FIXED_ASSET', 'DEBIT', 'NONE', 'OUT_OF_SCOPE', '2000-01-01', 1250, 1, 0)",
                ENTITY_ID);
        accts = foundationService.listAccounts(ENTITY_ID, true).stream()
                .collect(Collectors.toMap(AccountView::getCode, a -> a));
        postSimpleEntry(LocalDate.of(2026, 4, 2), "1250", "1120", "1000000", "土地取得");

        BsReconciliationView rec = fixedAssetService.reconcileWithBalanceSheet(ENTITY_ID, p1.getId());
        assertThat(rec.isAllMatched()).isTrue();
        // PC(200,000) + 一括(100,000) + ソフト(96,000) = 396,000
        assertThat(rec.getTotalLedgerBookValue()).isEqualByComparingTo("396000");
        assertThat(rec.getTotalGlBalance()).isEqualByComparingTo("396000");
        var sharedRow = rec.getRows().stream()
                .filter(r -> "1210+1220".equals(r.getAccountCode()))
                .findFirst().orElseThrow();
        assertThat(sharedRow.getLedgerBookValue()).isEqualByComparingTo("300000");
        assertThat(sharedRow.getGlBalance()).isEqualByComparingTo("300000");
        assertThat(rec.getRows()).noneMatch(r -> "1250".equals(r.getAccountCode()));

        // 低2: 第1期の償却が DRAFT のまま第2期の償却を実行してもスキップされる
        FixedAssetView p1DraftAsset = fixedAssetService.createAsset(assetReq("FA-P1D", "前期下書きテスト",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));
        DepreciationRunResult p1DraftRun = fixedAssetService.runDepreciation(y1);
        assertThat(p1DraftRun.getCreatedCount()).isEqualTo(1);
        assertThat(p1DraftRun.getItems().get(0).getFixedAssetId()).isEqualTo(p1DraftAsset.getId());
        DepreciationRunRequest y2 = new DepreciationRunRequest();
        y2.setLegalEntityId(ENTITY_ID);
        y2.setPeriodId(p2.getId());
        y2.setRunScope("YEAR_END");
        DepreciationRunResult p2Skipped = fixedAssetService.runDepreciation(y2);
        assertThat(p2Skipped.getItems()).noneMatch(i -> i.getFixedAssetId().equals(p1DraftAsset.getId()));
        entryService.deleteDraft(p1DraftRun.getCreatedDraftIds().get(0));

        // 低3: 除売却日より後の月(2026-10)の月次見積が確定済なら 2026-09-30 の除売却は 409
        FixedAssetView laterAsset = fixedAssetService.createAsset(assetReq("FA-LAT", "後月確定テスト",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));
        DepreciationRunRequest mOct = new DepreciationRunRequest();
        mOct.setLegalEntityId(ENTITY_ID);
        mOct.setPeriodId(p1.getId());
        mOct.setRunScope("MONTHLY");
        mOct.setTargetMonth("2026-10");
        DepreciationRunResult octRes = fixedAssetService.runDepreciation(mOct);
        Long octDraftForLater = octRes.getItems().stream()
                .filter(i -> i.getFixedAssetId().equals(laterAsset.getId()))
                .findFirst().orElseThrow().getDraftId();
        entryService.postDraft(octDraftForLater);
        DisposalRequest earlyDisp = new DisposalRequest();
        earlyDisp.setDisposalType("RETIREMENT");
        earlyDisp.setDisposalDate(LocalDate.of(2026, 9, 30));
        assertThatThrownBy(() -> fixedAssetService.disposeAsset(laterAsset.getId(), earlyDisp))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("laterMonthDeprAlreadyPosted");
        assertThat(pc.getId()).isNotNull();
        assertThat(lump.getId()).isNotNull();
    }

    @Test
    void 第2回レビュー指摘_低4_期中償却未確定のまま除売却確定は409() {
        FixedAssetView pc = fixedAssetService.createAsset(assetReq("FA-D4A", "低4未確定テスト",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));
        DisposalRequest ret = new DisposalRequest();
        ret.setDisposalType("RETIREMENT");
        ret.setDisposalDate(LocalDate.of(2026, 9, 30));
        DisposalResult d = fixedAssetService.disposeAsset(pc.getId(), ret);
        assertThatThrownBy(() -> entryService.postDraft(d.getDisposalDraftId()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("disposalDeprNotPosted");
    }

    @Test
    void 第2回レビュー指摘_低4_期中償却削除後の除売却確定は409() {
        FixedAssetView pc = fixedAssetService.createAsset(assetReq("FA-D4B", "低4削除テスト",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null));
        DisposalRequest ret = new DisposalRequest();
        ret.setDisposalType("RETIREMENT");
        ret.setDisposalDate(LocalDate.of(2026, 9, 30));
        DisposalResult d = fixedAssetService.disposeAsset(pc.getId(), ret);
        entryService.deleteDraft(d.getDepreciationDraftId());
        assertThatThrownBy(() -> entryService.postDraft(d.getDisposalDraftId()))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("disposalDeprNotPosted");
    }

    @Test
    void 償却資産申告の項目を保存して返し旧クライアントの更新では消さない() {
        FixedAssetSaveRequest req = assetReq("FA-ELT1", "架空申告対象PC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        req.setEltDepreciableType(6);
        req.setEltSubmissionGroupCode("13101");
        req.setEltSubmissionOfficeCode("101");
        req.setEltSubmissionName("架空区");
        req.setEltReportFlag(1);
        req.setEltReportReason("対象のため");
        req.setEltQuantity(3);
        req.setEltOwnerCode("OWN1");
        FixedAssetView created = fixedAssetService.createAsset(req);
        assertThat(created.getEltDepreciableType()).isEqualTo(6);
        assertThat(created.getEltSubmissionGroupCode()).isEqualTo("13101");
        assertThat(created.getEltSubmissionOfficeCode()).isEqualTo("101");
        assertThat(created.getEltSubmissionName()).isEqualTo("架空区");
        assertThat(created.getEltReportFlag()).isEqualTo(1);
        assertThat(created.getEltReportReason()).isEqualTo("対象のため");
        assertThat(created.getEltQuantity()).isEqualTo(3);
        assertThat(created.getEltOwnerCode()).isEqualTo("OWN1");

        // elt* を1つも送らない旧クライアントの更新では、既存値を消さない
        FixedAssetSaveRequest legacy = assetReq("FA-ELT1", "架空申告対象PC（改名）",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        legacy.setVersion(created.getVersion());
        FixedAssetView kept = fixedAssetService.updateAsset(created.getId(), legacy);
        assertThat(kept.getEltDepreciableType()).isEqualTo(6);
        assertThat(kept.getEltSubmissionGroupCode()).isEqualTo("13101");
        assertThat(kept.getEltReportFlag()).isEqualTo(1);
        assertThat(kept.getEltQuantity()).isEqualTo(3);

        // elt* を送る全量送信では null が消す。数量だけは null でも既存値を残す
        FixedAssetSaveRequest clear = assetReq("FA-ELT1", "架空申告対象PC（改名）",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        clear.setVersion(kept.getVersion());
        clear.setEltDepreciableType(null);
        clear.setEltSubmissionGroupCode(null);
        clear.setEltSubmissionOfficeCode(null);
        clear.setEltSubmissionName(null);
        clear.setEltReportFlag(null);
        clear.setEltReportReason(null);
        clear.setEltQuantity(null);
        clear.setEltOwnerCode(null);
        FixedAssetView cleared = fixedAssetService.updateAsset(created.getId(), clear);
        assertThat(cleared.getEltDepreciableType()).isNull();
        assertThat(cleared.getEltSubmissionGroupCode()).isNull();
        assertThat(cleared.getEltReportFlag()).isNull();
        assertThat(cleared.getEltOwnerCode()).isNull();
        assertThat(cleared.getEltQuantity()).isEqualTo(3);

        // 少額特例の資産でも耐用年数を残す（償却資産申告の種類別明細書・列27に要る。
        // 消すと申告CSVが耐用年数不足で止まり、台帳からも直せなくなる）
        FixedAssetSaveRequest smeReq = assetReq("FA-ELT3", "架空少額特例PC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "200000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "SME_IMMEDIATE", "IMMEDIATE", 4, "INDIRECT", null);
        FixedAssetView sme = fixedAssetService.createAsset(smeReq);
        assertThat(sme.getUsefulLifeYears()).isEqualTo(4);

        // 上書きに理由が無い保存は、償却資産一覧の編集と同じ検証で断る
        FixedAssetSaveRequest noReason = assetReq("FA-ELT4", "架空理由なしPC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        noReason.setEltReportFlag(0);
        assertThatThrownBy(() -> fixedAssetService.createAsset(noReason))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("assetReportReasonRequired");

        // 提出先コードが片方だけのときは、償却資産一覧の編集と同じ検証で断る
        FixedAssetSaveRequest bad = assetReq("FA-ELT2", "架空提出先不正PC",
                "TANGIBLE", "TOOLS_EQUIPMENT", "400000", LocalDate.of(2026, 4, 1),
                "1210", "1219", "6250", "NORMAL", "DECLINING_BALANCE_200", 4, "INDIRECT", null);
        bad.setEltSubmissionGroupCode("13101");
        assertThatThrownBy(() -> fixedAssetService.createAsset(bad))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("assetSubmissionInvalid");
    }

    private LineRequest simpleLine(String side, String acctCode, String amount) {
        LineRequest l = new LineRequest();
        l.setSide(side);
        l.setAccountId(accts.get(acctCode).getId());
        l.setAmount(new BigDecimal(amount));
        return l;
    }

    private FixedAssetSaveRequest assetReq(String code, String name, String kind, String cat,
                                           String cost, LocalDate date, String acct, String accum, String exp,
                                           String treatment, String method, Integer life, String postingMode,
                                           Long mAssetId) {
        FixedAssetSaveRequest r = new FixedAssetSaveRequest();
        r.setLegalEntityId(ENTITY_ID);
        r.setAssetCode(code);
        r.setName(name);
        r.setAssetKind(kind);
        r.setAssetCategory(cat);
        r.setAcquisitionCost(new BigDecimal(cost));
        r.setAcquisitionDate(date);
        r.setInServiceDate(date);
        r.setAccountId(accts.get(acct).getId());
        r.setAccumDeprAccountId(accum == null ? null : accts.get(accum).getId());
        r.setExpenseAccountId(accts.get(exp).getId());
        r.setDepreciationTreatment(treatment);
        r.setDepreciationMethod(method);
        r.setUsefulLifeYears(life);
        r.setDeferredAmortYears(5);
        r.setPostingMode(postingMode);
        r.setMAssetId(mAssetId);
        return r;
    }

    private void postSimpleEntry(LocalDate date, String debitCode, String creditCode, String amount, String summary) {
        DraftSaveRequest r = new DraftSaveRequest();
        r.setLegalEntityId(ENTITY_ID);
        r.setTransactionDate(date);
        r.setEntryType("NORMAL");
        r.setSummary(summary);
        LineRequest d = new LineRequest();
        d.setSide("DEBIT");
        d.setAccountId(accts.get(debitCode).getId());
        d.setAmount(new BigDecimal(amount));
        LineRequest c = new LineRequest();
        c.setSide("CREDIT");
        c.setAccountId(accts.get(creditCode).getId());
        c.setAmount(new BigDecimal(amount));
        r.setLines(List.of(d, c));
        entryService.postDirect(r);
    }

    private static void loginAdmin() {
        SysUser admin = new SysUser();
        admin.setId(1L);
        admin.setUsername("admin");
        admin.setPassword("dummy");
        admin.setRole("管理者");
        admin.setStatus(1);
        LoginUser lu = new LoginUser(admin,
                List.of(new org.springframework.security.core.authority.SimpleGrantedAuthority("ROLE_管理者")),
                "default");
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(lu, null, lu.getAuthorities()));
    }
}
