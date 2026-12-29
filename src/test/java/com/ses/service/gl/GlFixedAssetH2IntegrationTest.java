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
                "1310", null, "7120", "DEFERRED_ARBITRARY", "ARBITRARY", null, "DIRECT", null));
        assertThat(founding.getResidualValue()).isEqualByComparingTo("0");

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
