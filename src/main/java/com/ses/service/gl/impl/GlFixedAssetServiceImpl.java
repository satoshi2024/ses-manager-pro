package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.lowagie.text.Document;
import com.lowagie.text.Element;
import com.lowagie.text.Font;
import com.lowagie.text.PageSize;
import com.lowagie.text.Paragraph;
import com.lowagie.text.Phrase;
import com.lowagie.text.pdf.BaseFont;
import com.lowagie.text.pdf.PdfPCell;
import com.lowagie.text.pdf.PdfPTable;
import com.lowagie.text.pdf.PdfWriter;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.CsvUtils;
import com.ses.common.util.PdfFontUtils;
import com.ses.dto.gl.GlFixedAssetDtos.Beppyo16Row;
import com.ses.dto.gl.GlFixedAssetDtos.Beppyo16SummaryView;
import com.ses.dto.gl.GlFixedAssetDtos.BsReconciliationRow;
import com.ses.dto.gl.GlFixedAssetDtos.BsReconciliationView;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralDraftRunResult;
import com.ses.dto.gl.GlFixedAssetDtos.DeferralLineView;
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
import com.ses.dto.gl.GlFixedAssetDtos.LinkableMAssetView;
import com.ses.dto.gl.GlJournalDtos.DraftSaveRequest;
import com.ses.dto.gl.GlJournalDtos.DraftView;
import com.ses.dto.gl.GlJournalDtos.LineRequest;
import com.ses.entity.Asset;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlDeferralSchedule;
import com.ses.entity.gl.GlDeferralScheduleLine;
import com.ses.entity.gl.GlDepreciationRate;
import com.ses.entity.gl.GlEntry;
import com.ses.entity.gl.GlFixedAsset;
import com.ses.entity.gl.GlFixedAssetDepreciation;
import com.ses.entity.gl.GlLine;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;
import com.ses.mapper.AssetMapper;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlBookMapper;
import com.ses.mapper.gl.GlDeferralScheduleLineMapper;
import com.ses.mapper.gl.GlDeferralScheduleMapper;
import com.ses.mapper.gl.GlDepreciationRateMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlFixedAssetDepreciationMapper;
import com.ses.mapper.gl.GlFixedAssetMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlSettingMapper;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.GlDepreciationCalculator;
import com.ses.service.gl.GlDepreciationCalculator.CalculationInput;
import com.ses.service.gl.GlDepreciationCalculator.CalculationResult;
import com.ses.service.gl.GlDepreciationCalculator.DeferralMonthItem;
import com.ses.service.gl.GlDepreciationCalculator.TreatmentEvaluation;
import com.ses.service.gl.GlDraftLifecycleListener;
import com.ses.service.gl.GlEntryService;
import com.ses.service.gl.GlFixedAssetService;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.GlTaxCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.awt.Color;
import java.io.BufferedWriter;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 固定資産台帳・減価償却・前払費用・繰延資産（AC-11 #1575）サービス実装。 */
@Service
@RequiredArgsConstructor
public class GlFixedAssetServiceImpl implements GlFixedAssetService, GlDraftLifecycleListener {

    private static final Charset MS932 = Charset.forName("MS932");
    private static final Set<String> VALID_KINDS = Set.of("TANGIBLE", "INTANGIBLE", "DEFERRED");
    private static final Set<String> VALID_TREATMENTS = Set.of("NORMAL", "LUMP_SUM_3Y", "SME_IMMEDIATE", "EXPENSE", "DEFERRED_ARBITRARY");
    private static final Set<String> VALID_METHODS = Set.of("DECLINING_BALANCE_200", "STRAIGHT_LINE", "LUMP_SUM_3Y", "IMMEDIATE", "ARBITRARY");
    private static final Set<String> VALID_POSTING_MODES = Set.of("INDIRECT", "DIRECT");

    private final org.springframework.context.MessageSource messageSource;
    private final GlScopeService scopeService;
    private final GlFoundationService foundationService;
    private final GlEntryService entryService;
    private final GlFixedAssetMapper assetMapper;
    private final GlEntryMapper entryMapper;
    private final GlFixedAssetDepreciationMapper deprMapper;
    private final GlDepreciationRateMapper rateMapper;
    private final GlDeferralScheduleMapper deferralMapper;
    private final GlDeferralScheduleLineMapper deferralLineMapper;
    private final GlAccountMapper accountMapper;
    private final GlPeriodMapper periodMapper;
    private final GlSettingMapper settingMapper;
    private final GlBookMapper bookMapper;
    private final AssetMapper mAssetMapper;
    private final PdfFontUtils pdfFontUtils;
    private final Clock clock;

    @Override
    public TreatmentEvaluation evaluateTreatments(Long legalEntityId, BigDecimal acquisitionCost,
                                                  LocalDate acquisitionDate, String assetKind,
                                                  LocalDate inServiceDate, Long excludeAssetId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        LocalDate refDate = inServiceDate != null ? inServiceDate
                : (acquisitionDate != null ? acquisitionDate : LocalDate.now(clock));
        GlPeriod period = periodMapper.selectByDate(tenantId, entityId, refDate);
        int periodMonths = period != null
                ? GlDepreciationCalculator.countCalendarMonths(period.getStartDate(), period.getEndDate())
                : 12;
        BigDecimal smeUsed = period != null
                ? sumSmeUsedInPeriod(tenantId, entityId, period, excludeAssetId)
                : BigDecimal.ZERO;
        return GlDepreciationCalculator.evaluateTreatments(
                acquisitionCost, acquisitionDate, assetKind, periodMonths, smeUsed);
    }

    @Override
    public List<GlDepreciationRate> listRates() {
        return rateMapper.selectList(new LambdaQueryWrapper<GlDepreciationRate>()
                .orderByAsc(GlDepreciationRate::getUsefulLife));
    }

    @Override
    public List<LinkableMAssetView> listLinkableMAssets(Long legalEntityId) {
        scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<Asset> assets = mAssetMapper.selectList(new LambdaQueryWrapper<Asset>()
                .and(w -> w.eq(Asset::getOwnerCompanyId, entityId).or().isNull(Asset::getOwnerCompanyId))
                .orderByDesc(Asset::getId));
        return assets.stream().map(a -> {
            LinkableMAssetView v = new LinkableMAssetView();
            v.setId(a.getId());
            v.setAssetTag(a.getAssetTag());
            v.setAssetName(a.getAssetName());
            v.setCategory(a.getCategory());
            v.setStatus(a.getStatus());
            v.setPurchaseDate(a.getPurchaseDate());
            v.setPurchasePrice(a.getPurchasePrice());
            v.setLocation(a.getLocation());
            return v;
        }).toList();
    }

    @Override
    public List<FixedAssetView> listAssets(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<GlFixedAsset> assets = assetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .orderByAsc(GlFixedAsset::getAssetCode));
        return toAssetViews(tenantId, entityId, assets);
    }

    @Override
    public FixedAssetView getAsset(Long id) {
        String tenantId = scopeService.requireTenantId();
        GlFixedAsset asset = requireAsset(id);
        return toAssetViews(tenantId, asset.getLegalEntityId(), List.of(asset)).get(0);
    }

    /** 固定資産台帳の訂正・削除の履歴（#1579）。直接生成する試験では未配線。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.gl.GlBusinessMasterHistoryRecorder masterHistoryRecorder;

    /** {@code before} が null なら登録。変更後は保存した行を読み直して残す。 */
    private void recordAssetHistory(GlFixedAsset before, Long assetId) {
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.fixedAsset(before, assetMapper.selectById(assetId));
        }
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public FixedAssetView createAsset(FixedAssetSaveRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        lockSmeLimit(tenantId, entityId, req);
        validateAssetRequest(tenantId, entityId, req, null);

        Long dup = assetMapper.selectCount(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .eq(GlFixedAsset::getAssetCode, req.getAssetCode().trim()));
        if (dup != null && dup > 0) {
            throw BusinessException.of(409, "error.gl.fixedAsset.duplicateCode");
        }

        GlFixedAsset entity = new GlFixedAsset();
        entity.setTenantId(tenantId);
        entity.setLegalEntityId(entityId);
        applyAssetFields(entity, req);
        entity.setStatus("ACTIVE");
        entity.setCreatedBy(scopeService.currentUserId());
        entity.setUpdatedBy(scopeService.currentUserId());
        entity.setVersion(0);
        entity.setDeletedFlag(0);
        try {
            assetMapper.insert(entity);
        } catch (DuplicateKeyException ex) {
            throw BusinessException.of(409, "error.gl.fixedAsset.duplicateCode");
        }
        recordAssetHistory(null, entity.getId());
        return toAssetViews(tenantId, entityId, List.of(entity)).get(0);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public FixedAssetView updateAsset(Long id, FixedAssetSaveRequest req) {
        String tenantId = scopeService.requireTenantId();
        // GL-R20: 償却の下書き作成（資産の行を lock する）と直列にし、計算に使った取得価額・耐用年数を後から変えさせない
        lockSmeLimit(tenantId, requireAsset(id).getLegalEntityId(), req);
        GlFixedAsset target = lockAsset(tenantId, id);
        Long entityId = target.getLegalEntityId();
        if (req.getVersion() != null && !Objects.equals(target.getVersion(), req.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        validateAssetRequest(tenantId, entityId, req, id);
        boolean hasActiveHistory = hasNonReversedDepreciation(tenantId, id)
                || target.getDisposalEntryId() != null
                || target.getDisposalDraftId() != null;
        if (hasActiveHistory) {
            BigDecimal newResidual = GlDepreciationCalculator.defaultResidualValue(
                    req.getAssetKind(), req.getDepreciationTreatment(), req.getResidualValue());
            String newPostingMode = resolveEffectivePostingMode(req);
            Long newAccumDeprAccountId = "DIRECT".equals(newPostingMode) ? null : req.getAccumDeprAccountId();
            // 耐用年数が償却額を決めるのは通常償却だけ。少額特例などでは申告用の
            // 耐用年数を後から入れられるよう、履歴があっても変更を止めない。
            Integer newLife = "NORMAL".equals(req.getDepreciationTreatment())
                    ? req.getUsefulLifeYears() : target.getUsefulLifeYears();
            if (!Objects.equals(target.getAssetKind(), req.getAssetKind())
                    || target.getAcquisitionCost().compareTo(req.getAcquisitionCost()) != 0
                    || !Objects.equals(target.getAcquisitionDate(), req.getAcquisitionDate())
                    || !Objects.equals(target.getInServiceDate(), req.getInServiceDate())
                    || !Objects.equals(target.getAccountId(), req.getAccountId())
                    || !Objects.equals(target.getAccumDeprAccountId(), newAccumDeprAccountId)
                    || !Objects.equals(target.getExpenseAccountId(), req.getExpenseAccountId())
                    || !Objects.equals(target.getDepreciationTreatment(), req.getDepreciationTreatment())
                    || !Objects.equals(target.getDepreciationMethod(), req.getDepreciationMethod())
                    || !Objects.equals(target.getUsefulLifeYears(), newLife)
                    || nz(target.getResidualValue()).compareTo(newResidual) != 0
                    || !Objects.equals(target.getPostingMode(), newPostingMode)) {
                throw BusinessException.of(409, "error.gl.fixedAsset.depreciatedCannotChangeCore");
            }
        }
        if (!Objects.equals(target.getAssetCode(), req.getAssetCode().trim())) {
            Long dup = assetMapper.selectCount(new LambdaQueryWrapper<GlFixedAsset>()
                    .eq(GlFixedAsset::getTenantId, tenantId)
                    .eq(GlFixedAsset::getLegalEntityId, entityId)
                    .eq(GlFixedAsset::getAssetCode, req.getAssetCode().trim())
                    .ne(GlFixedAsset::getId, id));
            if (dup != null && dup > 0) {
                throw BusinessException.of(409, "error.gl.fixedAsset.duplicateCode");
            }
        }
        GlFixedAsset before = assetMapper.selectById(id);
        applyAssetFields(target, req);
        target.setUpdatedBy(scopeService.currentUserId());
        int updated = assetMapper.update(null, new UpdateWrapper<GlFixedAsset>()
                .eq("id", target.getId())
                .eq("tenant_id", tenantId)
                .eq("version", target.getVersion())
                .set("asset_code", target.getAssetCode())
                .set("name", target.getName())
                .set("asset_kind", target.getAssetKind())
                .set("asset_category", target.getAssetCategory())
                .set("acquisition_date", target.getAcquisitionDate())
                .set("in_service_date", target.getInServiceDate())
                .set("acquisition_cost", target.getAcquisitionCost())
                .set("account_id", target.getAccountId())
                .set("accum_depr_account_id", target.getAccumDeprAccountId())
                .set("expense_account_id", target.getExpenseAccountId())
                .set("depreciation_treatment", target.getDepreciationTreatment())
                .set("depreciation_method", target.getDepreciationMethod())
                .set("useful_life_years", target.getUsefulLifeYears())
                .set("deferred_amort_years", target.getDeferredAmortYears())
                .set("residual_value", target.getResidualValue())
                .set("posting_mode", target.getPostingMode())
                .set("location", target.getLocation())
                .set("m_asset_id", target.getMAssetId())
                .set("acquisition_entry_id", target.getAcquisitionEntryId())
                .set("note", target.getNote())
                .set("elt_depreciable_type", target.getEltDepreciableType())
                .set("elt_submission_group_code", target.getEltSubmissionGroupCode())
                .set("elt_submission_office_code", target.getEltSubmissionOfficeCode())
                .set("elt_submission_name", target.getEltSubmissionName())
                .set("elt_report_flag", target.getEltReportFlag())
                .set("elt_report_reason", target.getEltReportReason())
                .set("elt_quantity", target.getEltQuantity())
                .set("elt_owner_code", target.getEltOwnerCode())
                .set("updated_by", target.getUpdatedBy())
                .setSql("version = version + 1"));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        recordAssetHistory(before, id);
        GlFixedAsset reloaded = assetMapper.selectById(id);
        return toAssetViews(tenantId, entityId, List.of(reloaded)).get(0);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteAsset(Long id) {
        String tenantId = scopeService.requireTenantId();
        GlFixedAsset target = requireAsset(id);
        long activeDepr = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, id)
                .ne(GlFixedAssetDepreciation::getStatus, "REVERSED"));
        if (activeDepr > 0 || target.getDisposalEntryId() != null || target.getDisposalDraftId() != null) {
            throw BusinessException.of(409, "error.gl.fixedAsset.hasHistoryCannotDelete");
        }
        assetMapper.deleteById(id);
        if (masterHistoryRecorder != null && masterHistoryRecorder.isActive()) {
            masterHistoryRecorder.fixedAsset(target, null);
        }
    }

    private void validateAssetRequest(String tenantId, Long entityId, FixedAssetSaveRequest req, Long excludeId) {
        if (!VALID_KINDS.contains(req.getAssetKind())) {
            throw BusinessException.of(400, "error.gl.fixedAsset.invalidKind");
        }
        if (!VALID_TREATMENTS.contains(req.getDepreciationTreatment())) {
            throw BusinessException.of(400, "error.gl.fixedAsset.invalidTreatment");
        }
        if (!VALID_METHODS.contains(req.getDepreciationMethod())) {
            throw BusinessException.of(400, "error.gl.fixedAsset.invalidMethod");
        }
        if (req.getPostingMode() != null && !VALID_POSTING_MODES.contains(req.getPostingMode())) {
            throw BusinessException.of(400, "error.gl.fixedAsset.invalidPostingMode");
        }
        if (req.getInServiceDate().isBefore(req.getAcquisitionDate())) {
            throw BusinessException.of(400, "error.gl.fixedAsset.invalidDates");
        }
        if (!GlTaxCalculator.isPositiveWholeYen(req.getAcquisitionCost())) {
            throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
        }
        requireAccount(tenantId, entityId, req.getAccountId());
        requireAccount(tenantId, entityId, req.getExpenseAccountId());
        if (req.getAccumDeprAccountId() != null) {
            requireAccount(tenantId, entityId, req.getAccumDeprAccountId());
        }
        if ("NORMAL".equals(req.getDepreciationTreatment())) {
            if (req.getUsefulLifeYears() == null || req.getUsefulLifeYears() < 2 || req.getUsefulLifeYears() > 100) {
                throw BusinessException.of(400, "error.gl.fixedAsset.invalidUsefulLife");
            }
            if (rateMapper.selectById(req.getUsefulLifeYears()) == null) {
                throw BusinessException.of(400, "error.gl.fixedAsset.invalidUsefulLife");
            }
        } else if (req.getUsefulLifeYears() != null
                && (req.getUsefulLifeYears() < 2 || req.getUsefulLifeYears() > 100)) {
            // 通常償却以外でも耐用年数は償却資産申告（種類別明細書の列27）に要るため、
            // 入っている場合は範囲だけ確かめて残す（少額特例の資産が申告で止まらないように）。
            throw BusinessException.of(400, "error.gl.fixedAsset.invalidUsefulLife");
        }
        if ("SME_IMMEDIATE".equals(req.getDepreciationTreatment())) {
            TreatmentEvaluation eval = evaluateTreatments(entityId, req.getAcquisitionCost(),
                    req.getAcquisitionDate(), req.getAssetKind(), req.getInServiceDate(), excludeId);
            boolean eligible = eval.options().stream()
                    .anyMatch(o -> "SME_IMMEDIATE".equals(o.treatmentCode()) && o.eligible());
            if (!eligible) {
                throw BusinessException.of(400, "error.gl.fixedAsset.smeNotEligible");
            }
        }
        if ("LUMP_SUM_3Y".equals(req.getDepreciationTreatment())
                && req.getAcquisitionCost().compareTo(GlDepreciationCalculator.LIMIT_200K) >= 0) {
            throw BusinessException.of(400, "error.gl.fixedAsset.lumpSumOverLimit");
        }
        if ("EXPENSE".equals(req.getDepreciationTreatment())
                && !"DEFERRED".equals(req.getAssetKind())
                && req.getAcquisitionCost().compareTo(GlDepreciationCalculator.LIMIT_100K) >= 0) {
            throw BusinessException.of(400, "error.gl.fixedAsset.expenseOverLimit");
        }
        if (req.isEltFieldsPresent()) {
            com.ses.service.gl.eltax.GlEltaxAssetService.validateSubmission(
                    req.getEltSubmissionGroupCode(), req.getEltSubmissionOfficeCode(), req.getEltOwnerCode());
            com.ses.service.gl.eltax.GlEltaxAssetService.validateReportOverride(
                    req.getEltReportFlag(), req.getEltReportReason());
        }
        if (req.getMAssetId() != null) {
            Asset m = mAssetMapper.selectById(req.getMAssetId());
            if (m == null || (m.getOwnerCompanyId() != null && !Objects.equals(entityId, m.getOwnerCompanyId()))) {
                throw BusinessException.of(404, "error.gl.fixedAsset.mAssetNotFound");
            }
        }
    }

    private void applyAssetFields(GlFixedAsset e, FixedAssetSaveRequest req) {
        e.setAssetCode(req.getAssetCode().trim());
        e.setName(req.getName().trim());
        e.setAssetKind(req.getAssetKind());
        e.setAssetCategory(req.getAssetCategory().trim());
        e.setAcquisitionDate(req.getAcquisitionDate());
        e.setInServiceDate(req.getInServiceDate());
        e.setAcquisitionCost(req.getAcquisitionCost().setScale(0, RoundingMode.UNNECESSARY));
        e.setAccountId(req.getAccountId());
        e.setExpenseAccountId(req.getExpenseAccountId());
        e.setDepreciationTreatment(req.getDepreciationTreatment());
        e.setDepreciationMethod(req.getDepreciationMethod());
        // 耐用年数は償却の扱いによらず残す。少額特例・一括償却でも、償却資産申告に
        // 出す（上書き含む）ときは種類別明細書の耐用年数（列27）が要るため。
        // 繰延資産には耐用年数が無い（償却の年数は繰延の償却年数）。画面の既定値などが来ても残さない（#1888）。
        e.setUsefulLifeYears("DEFERRED".equals(req.getAssetKind()) && !"NORMAL".equals(req.getDepreciationTreatment())
                ? null : req.getUsefulLifeYears());
        e.setDeferredAmortYears(req.getDeferredAmortYears() == null ? 5 : req.getDeferredAmortYears());
        e.setResidualValue(GlDepreciationCalculator.defaultResidualValue(
                req.getAssetKind(), req.getDepreciationTreatment(), req.getResidualValue()));
        String postingMode = resolveEffectivePostingMode(req);
        e.setPostingMode(postingMode);
        e.setAccumDeprAccountId("DIRECT".equals(postingMode) ? null : req.getAccumDeprAccountId());
        e.setLocation(blankToNull(req.getLocation()));
        e.setMAssetId(req.getMAssetId());
        e.setAcquisitionEntryId(req.getAcquisitionEntryId());
        e.setNote(blankToNull(req.getNote()));
        // 償却資産申告（#1580）: フォームは全量送信で null は消す。ただし elt* を1つも
        // 送らない旧クライアントの更新では既存値を残す（登録時は数量だけ既定1）。
        // 数量は null でも消さず、既存値（無ければ1）を残す。
        if (req.isEltFieldsPresent()) {
            e.setEltDepreciableType(req.getEltDepreciableType());
            e.setEltSubmissionGroupCode(blankToNull(req.getEltSubmissionGroupCode()));
            e.setEltSubmissionOfficeCode(blankToNull(req.getEltSubmissionOfficeCode()));
            e.setEltSubmissionName(blankToNull(req.getEltSubmissionName()));
            e.setEltReportFlag(req.getEltReportFlag());
            e.setEltReportReason(blankToNull(req.getEltReportReason()));
            e.setEltQuantity(req.getEltQuantity() != null ? req.getEltQuantity()
                    : e.getEltQuantity() != null ? e.getEltQuantity() : 1);
            e.setEltOwnerCode(blankToNull(req.getEltOwnerCode()));
        } else if (e.getEltQuantity() == null) {
            e.setEltQuantity(1);
        }
    }

    @Override
    public List<DepreciationPreviewItem> previewDepreciation(DepreciationRunRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        GlPeriod period = requirePeriod(tenantId, entityId, req.getPeriodId());
        String runScope = normalizeRunScope(req.getRunScope());
        String targetKey = resolveTargetMonthKey(runScope, req.getTargetMonth(), period);
        LocalDate sliceStart = "MONTHLY".equals(runScope) ? YearMonth.parse(targetKey).atDay(1) : period.getStartDate();
        LocalDate sliceEnd = "MONTHLY".equals(runScope) ? YearMonth.parse(targetKey).atEndOfMonth() : period.getEndDate();
        if (sliceStart.isBefore(period.getStartDate())) sliceStart = period.getStartDate();
        if (sliceEnd.isAfter(period.getEndDate())) sliceEnd = period.getEndDate();

        List<GlFixedAsset> assets = assetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .in(GlFixedAsset::getStatus, List.of("ACTIVE"))
                .orderByAsc(GlFixedAsset::getAssetCode));

        List<DepreciationPreviewItem> items = new ArrayList<>();
        for (GlFixedAsset a : assets) {
            if (a.getInServiceDate().isAfter(sliceEnd)) {
                continue;
            }
            GlFixedAssetDepreciation existing = findActiveRunRecord(tenantId, a.getId(), period.getId(), runScope, targetKey);
            DepreciationPreviewItem item = new DepreciationPreviewItem();
            item.setFixedAssetId(a.getId());
            item.setAssetCode(a.getAssetCode());
            item.setAssetName(a.getName());
            item.setAssetKind(a.getAssetKind());
            item.setTreatment(a.getDepreciationTreatment());
            item.setMethod(a.getDepreciationMethod());

            if (existing != null) {
                item.setAlreadyExists(true);
                item.setSkipReason(msg("gl.fixedAsset.skip.alreadyCreated", existing.getStatus()));
                item.setOpeningBookValue(existing.getOpeningBookValue());
                item.setDepreciationLimit(existing.getDepreciationLimit());
                item.setDepreciationAmount(existing.getDepreciationAmount());
                item.setClosingBookValue(existing.getClosingBookValue());
                item.setAppliedRate(existing.getAppliedRate());
                item.setRevisedRateApplied(Integer.valueOf(1).equals(existing.getRevisedRateApplied()));
                item.setPeriodMonths(existing.getPeriodMonths());
                item.setUsedMonths(existing.getUsedMonths());
                items.add(item);
                continue;
            }

            String conflict = findSkipConflict(tenantId, a, period.getId(), runScope);
            BigDecimal custom = req.getCustomDeferredAmounts() == null ? null : req.getCustomDeferredAmounts().get(a.getId());
            CalculationResult calc = computeForSlice(tenantId, a, period, runScope, sliceStart, sliceEnd, null, custom);
            item.setOpeningBookValue(calc.openingBookValue());
            item.setDepreciationLimit(calc.depreciationLimit());
            item.setSuggestedAmount(calc.adjustedBeforeAmount() != null ? calc.adjustedBeforeAmount() : calc.depreciationAmount());
            item.setDepreciationAmount(calc.depreciationAmount());
            item.setClosingBookValue(calc.closingBookValue());
            item.setAppliedRate(calc.appliedRate());
            item.setRevisedRateApplied(calc.revisedRateApplied());
            item.setPeriodMonths(calc.periodMonths());
            item.setUsedMonths(calc.usedMonths());
            if (conflict != null) {
                item.setAlreadyExists(true);
                item.setSkipReason(conflict);
            } else if (calc.depreciationAmount().signum() <= 0) {
                item.setSkipReason(msg("gl.fixedAsset.skip.zero"));
            }
            items.add(item);
        }
        return items;
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DepreciationRunResult runDepreciation(DepreciationRunRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        // GL-R10: 期の行を最初に lock し、月次と期末・同じ償却の 2 回を直列にする。後の方は先の下書きを見て飛ばす
        requirePeriod(tenantId, entityId, req.getPeriodId());
        GlPeriod period = periodMapper.selectByIdForUpdate(req.getPeriodId(), tenantId);
        if ("FINALIZED".equals(period.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }
        String runScope = normalizeRunScope(req.getRunScope());
        String targetKey = resolveTargetMonthKey(runScope, req.getTargetMonth(), period);
        LocalDate sliceStart = "MONTHLY".equals(runScope) ? YearMonth.parse(targetKey).atDay(1) : period.getStartDate();
        LocalDate sliceEnd = "MONTHLY".equals(runScope) ? YearMonth.parse(targetKey).atEndOfMonth() : period.getEndDate();
        if (sliceStart.isBefore(period.getStartDate())) sliceStart = period.getStartDate();
        if (sliceEnd.isAfter(period.getEndDate())) sliceEnd = period.getEndDate();

        List<GlFixedAsset> assets = assetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .eq(GlFixedAsset::getStatus, "ACTIVE")
                .orderByAsc(GlFixedAsset::getAssetCode));

        int created = 0;
        int skipped = 0;
        BigDecimal totalAmt = BigDecimal.ZERO;
        List<Long> draftIds = new ArrayList<>();
        List<DepreciationHistoryView> historyViews = new ArrayList<>();

        for (GlFixedAsset candidate : assets) {
            // 除却・台帳の変更と直列にし、lock が取れた後の内容で計算する（GL-R10・R20）
            GlFixedAsset a = assetMapper.selectByIdForUpdate(candidate.getId(), tenantId);
            if (a == null || !"ACTIVE".equals(a.getStatus()) || a.getDisposalDraftId() != null
                    || a.getInServiceDate().isAfter(sliceEnd)) {
                continue;
            }
            GlFixedAssetDepreciation existing = findActiveRunRecord(tenantId, a.getId(), period.getId(), runScope, targetKey);
            if (existing != null || findSkipConflict(tenantId, a, period.getId(), runScope) != null) {
                skipped++;
                continue;
            }
            BigDecimal custom = req.getCustomDeferredAmounts() == null ? null : req.getCustomDeferredAmounts().get(a.getId());
            CalculationResult calc = computeForSlice(tenantId, a, period, runScope, sliceStart, sliceEnd, null, custom);
            if (calc.depreciationAmount().signum() <= 0) {
                skipped++;
                continue;
            }

            // 償却下書きを作成（YEAR_END は CLOSING_ADJ、MONTHLY は NORMAL）
            DraftSaveRequest dr = new DraftSaveRequest();
            dr.setLegalEntityId(entityId);
            dr.setTransactionDate(sliceEnd);
            dr.setEntryType("YEAR_END".equals(runScope) ? "CLOSING_ADJ" : "NORMAL");
            dr.setSummary(("MONTHLY".equals(runScope) ? "減価償却見積(" + targetKey + "): " : "減価償却: ")
                    + a.getAssetCode() + " " + a.getName());
            Long creditAccountId = resolveCreditAccountId(a);
            dr.setLines(List.of(
                    line("DEBIT", a.getExpenseAccountId(), calc.depreciationAmount(), "FIXED_ASSET", a.getId(), a.getName(), null, "償却費"),
                    line("CREDIT", creditAccountId, calc.depreciationAmount(), "FIXED_ASSET", a.getId(), a.getName(), null,
                            "INDIRECT".equals(a.getPostingMode()) ? "減価償却累計額" : a.getName())
            ));
            DraftView draft = entryService.createDraftWithSource(dr, GlEntryService.SRC_FIXED_ASSET_DEPRECIATION,
                    a.getId(), runScope + ":" + targetKey);

            // REVERSED 行があれば上書き再利用する（一意制約を維持しつつ再実行を可能にする）
            GlFixedAssetDepreciation reversed = deprMapper.selectOne(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                    .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                    .eq(GlFixedAssetDepreciation::getFixedAssetId, a.getId())
                    .eq(GlFixedAssetDepreciation::getPeriodId, period.getId())
                    .eq(GlFixedAssetDepreciation::getRunScope, runScope)
                    .eq(GlFixedAssetDepreciation::getTargetMonthKey, targetKey));
            GlFixedAssetDepreciation rec = reversed != null ? reversed : new GlFixedAssetDepreciation();
            rec.setTenantId(tenantId);
            rec.setLegalEntityId(entityId);
            rec.setFixedAssetId(a.getId());
            rec.setPeriodId(period.getId());
            rec.setRunScope(runScope);
            rec.setTargetMonthKey(targetKey);
            rec.setOpeningBookValue(calc.openingBookValue());
            rec.setDepreciationLimit(calc.depreciationLimit());
            rec.setDepreciationAmount(calc.depreciationAmount());
            rec.setClosingBookValue(calc.closingBookValue());
            rec.setRevisedAcquisitionCost(calc.revisedAcquisitionCost());
            rec.setRevisedRateApplied(calc.revisedRateApplied() ? 1 : 0);
            rec.setPeriodMonths(calc.periodMonths());
            rec.setUsedMonths(calc.usedMonths());
            rec.setAppliedRate(calc.appliedRate());
            rec.setDraftId(draft.getId());
            rec.setEntryId(null);
            rec.setStatus("DRAFT");
            rec.setCreatedBy(scopeService.currentUserId());
            if (reversed == null) {
                rec.setVersion(0);
                deprMapper.insert(rec);
            } else {
                int reused = deprMapper.update(null, new UpdateWrapper<GlFixedAssetDepreciation>()
                        .eq("id", rec.getId())
                        .eq("tenant_id", tenantId)
                        .eq("status", "REVERSED")
                        .eq("version", rec.getVersion())
                        .set("opening_book_value", rec.getOpeningBookValue())
                        .set("depreciation_limit", rec.getDepreciationLimit())
                        .set("depreciation_amount", rec.getDepreciationAmount())
                        .set("closing_book_value", rec.getClosingBookValue())
                        .set("revised_acquisition_cost", rec.getRevisedAcquisitionCost())
                        .set("revised_rate_applied", rec.getRevisedRateApplied())
                        .set("period_months", rec.getPeriodMonths())
                        .set("used_months", rec.getUsedMonths())
                        .set("applied_rate", rec.getAppliedRate())
                        .set("draft_id", rec.getDraftId())
                        .set("entry_id", null)
                        .set("status", "DRAFT")
                        .set("created_by", rec.getCreatedBy())
                        .setSql("version = version + 1"));
                requireOneRow(reused);
                rec = deprMapper.selectById(rec.getId());
            }

            created++;
            totalAmt = totalAmt.add(calc.depreciationAmount());
            draftIds.add(draft.getId());
            historyViews.add(toHistoryView(rec, a, period, null));
        }

        DepreciationRunResult res = new DepreciationRunResult();
        res.setPeriodId(period.getId());
        res.setRunScope(runScope);
        res.setTargetMonthKey(targetKey);
        res.setCreatedCount(created);
        res.setSkippedCount(skipped);
        res.setTotalDepreciationAmount(totalAmt);
        res.setCreatedDraftIds(draftIds);
        res.setItems(historyViews);
        return res;
    }

    private CalculationResult computeForSlice(String tenantId, GlFixedAsset a, GlPeriod period,
                                              String runScope, LocalDate sliceStart, LocalDate sliceEnd,
                                              LocalDate disposalDate, BigDecimal customDeferredAmount) {
        List<GlFixedAssetDepreciation> priorPosted = deprMapper.selectList(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, a.getId())
                .eq(GlFixedAssetDepreciation::getStatus, "POSTED")
                .orderByAsc(GlFixedAssetDepreciation::getId));

        BigDecimal totalPostedAll = BigDecimal.ZERO;
        BigDecimal postedInCurrentPeriod = BigDecimal.ZERO;
        BigDecimal priorRevisedAcq = null;
        boolean priorRevisedApplied = false;
        int priorLumpSumMonths = 0;
        Set<Long> priorLumpSumPeriodIds = new HashSet<>();

        for (GlFixedAssetDepreciation d : priorPosted) {
            totalPostedAll = totalPostedAll.add(nz(d.getDepreciationAmount()));
            if (Objects.equals(d.getPeriodId(), period.getId())) {
                postedInCurrentPeriod = postedInCurrentPeriod.add(nz(d.getDepreciationAmount()));
            } else {
                if (Integer.valueOf(1).equals(d.getRevisedRateApplied())) {
                    priorRevisedApplied = true;
                    priorRevisedAcq = d.getRevisedAcquisitionCost();
                }
                if ("LUMP_SUM_3Y".equals(a.getDepreciationTreatment())) {
                    priorLumpSumPeriodIds.add(d.getPeriodId());
                }
            }
        }
        if ("LUMP_SUM_3Y".equals(a.getDepreciationTreatment()) && !priorLumpSumPeriodIds.isEmpty()) {
            for (GlPeriod pp : periodMapper.selectBatchIds(priorLumpSumPeriodIds)) {
                priorLumpSumMonths += GlDepreciationCalculator.countCalendarMonths(pp.getStartDate(), pp.getEndDate());
            }
        }

        BigDecimal openingAtPeriodStart = a.getAcquisitionCost().subtract(totalPostedAll.subtract(postedInCurrentPeriod)).max(BigDecimal.ZERO);
        BigDecimal currentBookValue = a.getAcquisitionCost().subtract(totalPostedAll).max(BigDecimal.ZERO);
        GlDepreciationRate rate = a.getUsefulLifeYears() == null ? null : rateMapper.selectById(a.getUsefulLifeYears());

        if ("MONTHLY".equals(runScope)) {
            CalculationResult fullPeriod = GlDepreciationCalculator.calculatePeriodDepreciation(
                    new CalculationInput(a.getAssetKind(), a.getDepreciationTreatment(), a.getDepreciationMethod(),
                            a.getAcquisitionCost(), openingAtPeriodStart, priorRevisedAcq, priorRevisedApplied,
                            priorLumpSumMonths, a.getUsefulLifeYears(), a.getDeferredAmortYears(), a.getResidualValue(),
                            a.getInServiceDate(), period.getStartDate(), period.getEndDate(), disposalDate, customDeferredAmount),
                    rate);
            BigDecimal monthlyEst = fullPeriod.depreciationAmount()
                    .divide(BigDecimal.valueOf(Math.max(fullPeriod.periodMonths(), 1)), 0, RoundingMode.DOWN);
            BigDecimal residual = GlDepreciationCalculator.defaultResidualValue(a.getAssetKind(), a.getDepreciationTreatment(), a.getResidualValue());
            BigDecimal maxAvail = currentBookValue.subtract(residual).max(BigDecimal.ZERO);
            BigDecimal amt = monthlyEst.min(maxAvail);
            return new CalculationResult(1, 1, currentBookValue, fullPeriod.depreciationLimit(), amt,
                    currentBookValue.subtract(amt), fullPeriod.revisedAcquisitionCost(), fullPeriod.revisedRateApplied(),
                    fullPeriod.appliedRate(), fullPeriod.annualGuaranteeAmount(), amt);
        }

        // YEAR_END または DISPOSAL: 期首残高から年間償却額を算出し、既計上の月次見積額を差し引く
        CalculationResult full = GlDepreciationCalculator.calculatePeriodDepreciation(
                new CalculationInput(a.getAssetKind(), a.getDepreciationTreatment(), a.getDepreciationMethod(),
                        a.getAcquisitionCost(), openingAtPeriodStart, priorRevisedAcq, priorRevisedApplied,
                        priorLumpSumMonths, a.getUsefulLifeYears(), a.getDeferredAmortYears(), a.getResidualValue(),
                        a.getInServiceDate(), period.getStartDate(), period.getEndDate(), disposalDate, customDeferredAmount),
                rate);
        BigDecimal residual = GlDepreciationCalculator.defaultResidualValue(a.getAssetKind(), a.getDepreciationTreatment(), a.getResidualValue());
        BigDecimal maxAvail = currentBookValue.subtract(residual).max(BigDecimal.ZERO);
        BigDecimal remainingLimit = full.depreciationAmount().subtract(postedInCurrentPeriod).max(BigDecimal.ZERO).min(maxAvail);
        return new CalculationResult(full.periodMonths(), full.usedMonths(), currentBookValue, full.depreciationLimit(),
                remainingLimit, currentBookValue.subtract(remainingLimit), full.revisedAcquisitionCost(),
                full.revisedRateApplied(), full.appliedRate(), full.annualGuaranteeAmount(), full.adjustedBeforeAmount());
    }

    @Override
    public List<DepreciationHistoryView> listDepreciationHistory(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        LambdaQueryWrapper<GlFixedAssetDepreciation> q = new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getLegalEntityId, entityId)
                .orderByDesc(GlFixedAssetDepreciation::getId);
        if (periodId != null) {
            q.eq(GlFixedAssetDepreciation::getPeriodId, periodId);
        }
        List<GlFixedAssetDepreciation> rows = deprMapper.selectList(q);
        Map<Long, GlFixedAsset> assetMap = assetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                        .eq(GlFixedAsset::getTenantId, tenantId)
                        .eq(GlFixedAsset::getLegalEntityId, entityId))
                .stream().collect(Collectors.toMap(GlFixedAsset::getId, x -> x));
        Map<Long, GlPeriod> periodMap = periodMapper.selectList(new LambdaQueryWrapper<GlPeriod>()
                        .eq(GlPeriod::getTenantId, tenantId)
                        .eq(GlPeriod::getLegalEntityId, entityId))
                .stream().collect(Collectors.toMap(GlPeriod::getId, x -> x));
        Map<Long, Integer> entryNumbers = entryNumbers(tenantId, entityId,
                rows.stream().map(GlFixedAssetDepreciation::getEntryId).toList());
        return rows.stream().map(r -> toHistoryView(r, assetMap.get(r.getFixedAssetId()),
                periodMap.get(r.getPeriodId()), entryNumbers.get(r.getEntryId()))).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DisposalResult disposeAsset(Long id, DisposalRequest req) {
        String tenantId = scopeService.requireTenantId();
        // GL-R11: 資産の行を最初に lock し、同時に押しても除却・売却の下書きを 1 件だけにする
        GlFixedAsset asset = lockAsset(tenantId, id);
        Long entityId = asset.getLegalEntityId();
        if (!"RETIREMENT".equals(req.getDisposalType()) && !"SALE".equals(req.getDisposalType())) {
            throw BusinessException.of(400, "error.gl.fixedAsset.invalidDisposalType");
        }
        if ("RETIRED".equals(asset.getStatus()) || "SOLD".equals(asset.getStatus()) || asset.getDisposalDraftId() != null) {
            throw BusinessException.of(409, "error.gl.fixedAsset.alreadyDisposed");
        }
        if (req.getDisposalDate().isBefore(asset.getInServiceDate())) {
            throw BusinessException.of(400, "error.gl.fixedAsset.invalidDates");
        }
        GlPeriod period = periodMapper.selectByDate(tenantId, entityId, req.getDisposalDate());
        if (period == null) {
            throw BusinessException.of(400, "error.gl.period.notFoundForDate", req.getDisposalDate().toString());
        }
        if ("FINALIZED".equals(period.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }
        long pendingDrafts = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, asset.getId())
                .eq(GlFixedAssetDepreciation::getStatus, "DRAFT"));
        if (pendingDrafts > 0) {
            throw BusinessException.of(409, "error.gl.fixedAsset.pendingDraftExists");
        }
        long postedYearEnd = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, asset.getId())
                .eq(GlFixedAssetDepreciation::getPeriodId, period.getId())
                .eq(GlFixedAssetDepreciation::getRunScope, "YEAR_END")
                .eq(GlFixedAssetDepreciation::getStatus, "POSTED"));
        if (postedYearEnd > 0 && req.getDisposalDate().isBefore(period.getEndDate())) {
            throw BusinessException.of(409, "error.gl.fixedAsset.yearEndDeprAlreadyPosted");
        }
        String disposalYm = YearMonth.from(req.getDisposalDate()).toString();
        long postedLaterMonthly = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, asset.getId())
                .eq(GlFixedAssetDepreciation::getPeriodId, period.getId())
                .eq(GlFixedAssetDepreciation::getRunScope, "MONTHLY")
                .eq(GlFixedAssetDepreciation::getStatus, "POSTED")
                .gt(GlFixedAssetDepreciation::getTargetMonthKey, disposalYm));
        if (postedLaterMonthly > 0) {
            throw BusinessException.of(409, "error.gl.fixedAsset.laterMonthDeprAlreadyPosted");
        }
        GlFixedAssetDepreciation existingDispDepr = deprMapper.selectOne(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, asset.getId())
                .eq(GlFixedAssetDepreciation::getPeriodId, period.getId())
                .eq(GlFixedAssetDepreciation::getRunScope, "DISPOSAL")
                .eq(GlFixedAssetDepreciation::getTargetMonthKey, "DISPOSAL"));
        if (existingDispDepr != null && !"REVERSED".equals(existingDispDepr.getStatus())) {
            throw BusinessException.of(409, "error.gl.fixedAsset.disposalDeprAlreadyExists");
        }

        // 1) 除売却日までの期中償却下書きを計算・作成
        CalculationResult midCalc = computeForSlice(tenantId, asset, period, "DISPOSAL",
                period.getStartDate(), period.getEndDate(), req.getDisposalDate(), null);
        Long deprDraftId = null;
        BigDecimal midDepr = midCalc.depreciationAmount();
        if (midDepr.signum() > 0) {
            DraftSaveRequest dr = new DraftSaveRequest();
            dr.setLegalEntityId(entityId);
            dr.setTransactionDate(req.getDisposalDate());
            dr.setEntryType("NORMAL");
            dr.setSummary("除売却前減価償却: " + asset.getAssetCode() + " " + asset.getName());
            dr.setLines(List.of(
                    line("DEBIT", asset.getExpenseAccountId(), midDepr, "FIXED_ASSET", asset.getId(), asset.getName(), null, "期中償却費"),
                    line("CREDIT", resolveCreditAccountId(asset), midDepr, "FIXED_ASSET", asset.getId(), asset.getName(), null, "減価償却")
            ));
            DraftView d = entryService.createDraftWithSource(dr, GlEntryService.SRC_FIXED_ASSET_DEPRECIATION,
                    asset.getId(), "DISPOSAL");
            deprDraftId = d.getId();

            GlFixedAssetDepreciation rec = existingDispDepr != null ? existingDispDepr : new GlFixedAssetDepreciation();
            rec.setTenantId(tenantId);
            rec.setLegalEntityId(entityId);
            rec.setFixedAssetId(asset.getId());
            rec.setPeriodId(period.getId());
            rec.setRunScope("DISPOSAL");
            rec.setTargetMonthKey("DISPOSAL");
            rec.setOpeningBookValue(midCalc.openingBookValue());
            rec.setDepreciationLimit(midCalc.depreciationLimit());
            rec.setDepreciationAmount(midDepr);
            rec.setClosingBookValue(midCalc.closingBookValue());
            rec.setRevisedAcquisitionCost(midCalc.revisedAcquisitionCost());
            rec.setRevisedRateApplied(midCalc.revisedRateApplied() ? 1 : 0);
            rec.setPeriodMonths(midCalc.periodMonths());
            rec.setUsedMonths(midCalc.usedMonths());
            rec.setAppliedRate(midCalc.appliedRate());
            rec.setDraftId(deprDraftId);
            rec.setEntryId(null);
            rec.setStatus("DRAFT");
            rec.setCreatedBy(scopeService.currentUserId());
            if (existingDispDepr == null) {
                rec.setVersion(0);
                deprMapper.insert(rec);
            } else {
                int reused = deprMapper.update(null, new UpdateWrapper<GlFixedAssetDepreciation>()
                        .eq("id", rec.getId())
                        .eq("tenant_id", tenantId)
                        .eq("status", "REVERSED")
                        .eq("version", rec.getVersion())
                        .set("opening_book_value", rec.getOpeningBookValue())
                        .set("depreciation_limit", rec.getDepreciationLimit())
                        .set("depreciation_amount", rec.getDepreciationAmount())
                        .set("closing_book_value", rec.getClosingBookValue())
                        .set("revised_acquisition_cost", rec.getRevisedAcquisitionCost())
                        .set("revised_rate_applied", rec.getRevisedRateApplied())
                        .set("period_months", rec.getPeriodMonths())
                        .set("used_months", rec.getUsedMonths())
                        .set("applied_rate", rec.getAppliedRate())
                        .set("draft_id", rec.getDraftId())
                        .set("entry_id", null)
                        .set("status", "DRAFT")
                        .set("created_by", rec.getCreatedBy())
                        .setSql("version = version + 1"));
                requireOneRow(reused);
            }
        }

        BigDecimal bookVal = midCalc.closingBookValue();
        BigDecimal accumTotal = asset.getAcquisitionCost().subtract(bookVal).max(BigDecimal.ZERO);
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, req.getDisposalDate());
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting == null ? "DOWN" : setting.getTaxRoundingMode());
        boolean exclusive = setting == null || "EXCLUSIVE".equals(setting.getTaxAccountingMethod());

        Map<String, GlAccount> byCode = loadAccountsByCode(tenantId, entityId);
        List<LineRequest> dispLines = new ArrayList<>();
        BigDecimal saleExcl = BigDecimal.ZERO;
        BigDecimal saleTax = BigDecimal.ZERO;
        String taxCodeStr = null;
        BigDecimal gainOrLoss;

        if ("RETIREMENT".equals(req.getDisposalType())) {
            GlAccount lossAcct = requireByCode(byCode, GlDefaultAccounts.CODE_FIXED_ASSET_RETIREMENT_LOSS);
            if ("INDIRECT".equals(asset.getPostingMode()) && asset.getAccumDeprAccountId() != null) {
                if (accumTotal.signum() > 0) {
                    dispLines.add(line("DEBIT", asset.getAccumDeprAccountId(), accumTotal, "FIXED_ASSET", asset.getId(), asset.getName(), null, "累計額取崩"));
                }
                if (bookVal.signum() > 0) {
                    dispLines.add(line("DEBIT", lossAcct.getId(), bookVal, "FIXED_ASSET", asset.getId(), asset.getName(), "OUT_OF_SCOPE", "除却損"));
                }
                dispLines.add(line("CREDIT", asset.getAccountId(), asset.getAcquisitionCost(), "FIXED_ASSET", asset.getId(), asset.getName(), "OUT_OF_SCOPE", "資産除却"));
            } else {
                // 直接法で残存簿価0円（無形・一括償却済等）の場合は0円仕訳を作らず、期中償却がなければ即除却済・あれば確定待ちにする
                if (bookVal.signum() == 0) {
                    if (deprDraftId == null) {
                        assetMapper.update(null, new UpdateWrapper<GlFixedAsset>()
                                .eq("id", asset.getId())
                                .eq("tenant_id", tenantId)
                                .set("status", "RETIRED")
                                .set("disposal_date", req.getDisposalDate())
                                .set("disposal_type", "RETIREMENT")
                                .set("disposal_note", blankToNull(req.getNote()))
                                .set("updated_by", scopeService.currentUserId())
                                .setSql("version = version + 1"));
                    } else {
                        assetMapper.update(null, new UpdateWrapper<GlFixedAsset>()
                                .eq("id", asset.getId())
                                .eq("tenant_id", tenantId)
                                .set("disposal_date", req.getDisposalDate())
                                .set("disposal_type", "RETIREMENT")
                                .set("disposal_draft_id", deprDraftId)
                                .set("disposal_note", blankToNull(req.getNote()))
                                .set("updated_by", scopeService.currentUserId())
                                .setSql("version = version + 1"));
                    }
                    DisposalResult zeroOut = new DisposalResult();
                    zeroOut.setFixedAssetId(asset.getId());
                    zeroOut.setDisposalType("RETIREMENT");
                    zeroOut.setDisposalDate(req.getDisposalDate());
                    zeroOut.setMidPeriodDepreciation(midDepr);
                    zeroOut.setBookValueAtDisposal(BigDecimal.ZERO);
                    zeroOut.setSalePriceExclTax(BigDecimal.ZERO);
                    zeroOut.setSaleTaxAmount(BigDecimal.ZERO);
                    zeroOut.setGainOrLoss(BigDecimal.ZERO);
                    zeroOut.setDepreciationDraftId(deprDraftId);
                    zeroOut.setDisposalDraftId(deprDraftId);
                    return zeroOut;
                }
                dispLines.add(line("DEBIT", lossAcct.getId(), bookVal, "FIXED_ASSET", asset.getId(), asset.getName(), "OUT_OF_SCOPE", "除却損"));
                dispLines.add(line("CREDIT", asset.getAccountId(), bookVal, "FIXED_ASSET", asset.getId(), asset.getName(), "OUT_OF_SCOPE", "資産除却"));
            }
            gainOrLoss = bookVal.negate();
        } else {
            if (req.getSalePriceExclTax() == null || req.getSalePriceExclTax().signum() <= 0) {
                throw BusinessException.of(400, "error.gl.validation.amountPositive");
            }
            saleExcl = req.getSalePriceExclTax().setScale(0, RoundingMode.DOWN);
            taxCodeStr = (req.getSaleTaxCode() == null || req.getSaleTaxCode().isBlank()) ? "SALE_10" : req.getSaleTaxCode().trim();
            GlTaxCode taxCode = foundationService.resolveTaxCode(tenantId, taxCodeStr, req.getDisposalDate());
            saleTax = GlTaxCalculator.fromExclusive(saleExcl, taxCode, mode).fullTaxAmount();
            BigDecimal grossProceeds = saleExcl.add(saleTax);
            Long recvId = req.getReceivableAccountId() != null
                    ? req.getReceivableAccountId()
                    : requireByCode(byCode, GlDefaultAccounts.CODE_BANK).getId();

            dispLines.add(line("DEBIT", recvId, grossProceeds, "FIXED_ASSET", asset.getId(), asset.getName(), null, "売却代金"));
            if ("INDIRECT".equals(asset.getPostingMode()) && asset.getAccumDeprAccountId() != null) {
                if (accumTotal.signum() > 0) {
                    dispLines.add(line("DEBIT", asset.getAccumDeprAccountId(), accumTotal, "FIXED_ASSET", asset.getId(), asset.getName(), null, "累計額取崩"));
                }
                dispLines.add(line("CREDIT", asset.getAccountId(), asset.getAcquisitionCost(), "FIXED_ASSET", asset.getId(), asset.getName(), "OUT_OF_SCOPE", "資産売却"));
            } else {
                if (bookVal.signum() > 0) {
                    dispLines.add(line("CREDIT", asset.getAccountId(), bookVal, "FIXED_ASSET", asset.getId(), asset.getName(), "OUT_OF_SCOPE", "資産売却"));
                }
            }
            if (exclusive && saleTax.signum() > 0) {
                GlAccount outTax = requireByCode(byCode, GlDefaultAccounts.CODE_OUTPUT_TAX);
                dispLines.add(line("CREDIT", outTax.getId(), saleTax, "FIXED_ASSET", asset.getId(), asset.getName(), null, "仮受消費税等"));
                gainOrLoss = saleExcl.subtract(bookVal);
            } else {
                gainOrLoss = grossProceeds.subtract(bookVal);
            }
            if (gainOrLoss.signum() > 0) {
                GlAccount gainAcct = requireByCode(byCode, GlDefaultAccounts.CODE_FIXED_ASSET_SALE_GAIN);
                dispLines.add(line("CREDIT", gainAcct.getId(), gainOrLoss, "FIXED_ASSET", asset.getId(), asset.getName(), "OUT_OF_SCOPE", "売却益"));
            } else if (gainOrLoss.signum() < 0) {
                GlAccount lossAcct = requireByCode(byCode, GlDefaultAccounts.CODE_FIXED_ASSET_SALE_LOSS);
                dispLines.add(line("DEBIT", lossAcct.getId(), gainOrLoss.negate(), "FIXED_ASSET", asset.getId(), asset.getName(), "OUT_OF_SCOPE", "売却損"));
            }
        }

        DraftSaveRequest dispDraft = new DraftSaveRequest();
        dispDraft.setLegalEntityId(entityId);
        dispDraft.setTransactionDate(req.getDisposalDate());
        dispDraft.setEntryType("NORMAL");
        dispDraft.setSummary(("SALE".equals(req.getDisposalType()) ? "固定資産売却: " : "固定資産除却: ")
                + asset.getAssetCode() + " " + asset.getName());
        dispDraft.setLines(dispLines);
        DraftView dispCreated = entryService.createDraftWithSource(dispDraft, GlEntryService.SRC_FIXED_ASSET_DISPOSAL,
                asset.getId(), req.getDisposalType());

        asset.setDisposalDate(req.getDisposalDate());
        asset.setDisposalType(req.getDisposalType());
        asset.setSalePriceExclTax("SALE".equals(req.getDisposalType()) ? saleExcl : null);
        asset.setSaleTaxCode("SALE".equals(req.getDisposalType()) ? taxCodeStr : null);
        asset.setSaleTaxAmount("SALE".equals(req.getDisposalType()) ? saleTax : null);
        asset.setDisposalDraftId(dispCreated.getId());
        asset.setDisposalNote(blankToNull(req.getNote()));
        asset.setUpdatedBy(scopeService.currentUserId());
        requireOneRow(assetMapper.updateById(asset));

        DisposalResult out = new DisposalResult();
        out.setFixedAssetId(asset.getId());
        out.setDisposalType(req.getDisposalType());
        out.setDisposalDate(req.getDisposalDate());
        out.setMidPeriodDepreciation(midDepr);
        out.setBookValueAtDisposal(bookVal);
        out.setSalePriceExclTax(saleExcl);
        out.setSaleTaxAmount(saleTax);
        out.setGainOrLoss(gainOrLoss);
        out.setDepreciationDraftId(deprDraftId);
        out.setDisposalDraftId(dispCreated.getId());
        return out;
    }

    @Override
    public BsReconciliationView reconcileWithBalanceSheet(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = requirePeriod(tenantId, entityId, periodId);
        LocalDate asOf = period.getEndDate();

        List<GlFixedAsset> assets = assetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .le(GlFixedAsset::getAcquisitionDate, asOf));

        Map<Long, BigDecimal> postedByAsset = sumPostedDeprByAssetThroughPeriod(tenantId, entityId, asOf);
        Map<Long, GlAccount> acctMap = loadAccountsMap(tenantId, entityId);

        Map<Long, BigDecimal> ledgerByAcct = new LinkedHashMap<>();
        Set<Long> acctIds = new HashSet<>();
        for (GlFixedAsset a : assets) {
            if (("RETIRED".equals(a.getStatus()) || "SOLD".equals(a.getStatus()))
                    && a.getDisposalDate() != null && !a.getDisposalDate().isAfter(asOf)) {
                continue;
            }
            BigDecimal depr = postedByAsset.getOrDefault(a.getId(), BigDecimal.ZERO);
            BigDecimal bookVal = a.getAcquisitionCost().subtract(depr).max(BigDecimal.ZERO);
            ledgerByAcct.merge(a.getAccountId(), bookVal, BigDecimal::add);
            acctIds.add(a.getAccountId());
        }
        // 台帳の資産科目に対応する累計額科目（間接法のみ）を紐づける
        Map<Long, Set<Long>> accumByAssetAcct = new HashMap<>();
        Map<Long, Set<Long>> assetsByAccum = new HashMap<>();
        for (GlFixedAsset a : assets) {
            if ("INDIRECT".equals(a.getPostingMode()) && a.getAccumDeprAccountId() != null) {
                accumByAssetAcct.computeIfAbsent(a.getAccountId(), k -> new HashSet<>()).add(a.getAccumDeprAccountId());
                assetsByAccum.computeIfAbsent(a.getAccumDeprAccountId(), k -> new HashSet<>()).add(a.getAccountId());
            }
        }
        // 台帳管理対象（subledger_type = FIXED_ASSET）の固定資産・繰延資産区分でGL残高がある科目も比較対象へ含める（低7）
        for (GlAccount acct : acctMap.values()) {
            if (("FIXED_ASSET".equals(acct.getDisplaySection()) || "DEFERRED_ASSET".equals(acct.getDisplaySection()))
                    && "DEBIT".equals(acct.getNormalBalance())
                    && "FIXED_ASSET".equals(acct.getSubledgerType())) {
                BigDecimal gl = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, acct.getCode(), asOf));
                if (gl.signum() != 0) {
                    acctIds.add(acct.getId());
                }
            }
        }

        List<BsReconciliationRow> rows = new ArrayList<>();
        BigDecimal totalLedger = BigDecimal.ZERO;
        BigDecimal totalGl = BigDecimal.ZERO;
        boolean allMatched = true;

        List<Long> sortedIds = acctIds.stream()
                .sorted((x, y) -> acctMap.get(x).getCode().compareTo(acctMap.get(y).getCode()))
                .toList();
        // 中1: 同一の累計額科目を共有する資産科目は1グループにまとめ、累計額残高を1回だけ加算する
        Set<Long> visitedAssets = new HashSet<>();
        Set<Long> usedAccumIds = new HashSet<>();
        for (Long startId : sortedIds) {
            if (visitedAssets.contains(startId)) {
                continue;
            }
            java.util.ArrayDeque<Long> queue = new java.util.ArrayDeque<>();
            List<Long> groupAssetIds = new ArrayList<>();
            Set<Long> groupAccumIds = new HashSet<>();
            visitedAssets.add(startId);
            queue.add(startId);
            while (!queue.isEmpty()) {
                Long curId = queue.poll();
                groupAssetIds.add(curId);
                for (Long accumId : accumByAssetAcct.getOrDefault(curId, Set.of())) {
                    groupAccumIds.add(accumId);
                    for (Long neighborAssetId : assetsByAccum.getOrDefault(accumId, Set.of())) {
                        if (acctIds.contains(neighborAssetId) && visitedAssets.add(neighborAssetId)) {
                            queue.add(neighborAssetId);
                        }
                    }
                }
            }
            groupAssetIds.sort((x, y) -> acctMap.get(x).getCode().compareTo(acctMap.get(y).getCode()));
            usedAccumIds.addAll(groupAccumIds);

            BigDecimal ledger = BigDecimal.ZERO;
            BigDecimal glBal = BigDecimal.ZERO;
            for (Long aid : groupAssetIds) {
                GlAccount acct = acctMap.get(aid);
                ledger = ledger.add(ledgerByAcct.getOrDefault(aid, BigDecimal.ZERO));
                glBal = glBal.add(nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, acct.getCode(), asOf)));
            }
            for (Long accumId : groupAccumIds) {
                GlAccount accum = acctMap.get(accumId);
                if (accum != null) {
                    // 累計額は貸方残（sumNetDebit は負）なのでそのまま加算すると純簿価になる
                    glBal = glBal.add(nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, accum.getCode(), asOf)));
                }
            }
            BigDecimal diff = ledger.subtract(glBal);
            BsReconciliationRow row = new BsReconciliationRow();
            row.setAccountId(groupAssetIds.get(0));
            if (groupAssetIds.size() == 1) {
                GlAccount acct = acctMap.get(groupAssetIds.get(0));
                row.setAccountCode(acct.getCode());
                row.setAccountName(acct.getName());
            } else {
                row.setAccountCode(groupAssetIds.stream().map(i -> acctMap.get(i).getCode()).collect(Collectors.joining("+")));
                row.setAccountName(msg("gl.fixedAsset.sharedAccumulated",
                        groupAssetIds.stream().map(i -> acctMap.get(i).getName()).collect(Collectors.joining("・"))));
            }
            row.setLedgerBookValue(ledger);
            row.setGlBalance(glBal);
            row.setDifference(diff);
            row.setMatched(diff.signum() == 0);
            if (!row.isMatched()) {
                allMatched = false;
            }
            totalLedger = totalLedger.add(ledger);
            totalGl = totalGl.add(glBal);
            rows.add(row);
        }
        // どの間接法資産にも紐づかないのに残高のある累計額科目も不一致として検出する
        List<GlAccount> orphanAccums = acctMap.values().stream()
                .filter(a -> "ASSET".equals(a.getCategory())
                        && "FIXED_ASSET".equals(a.getSubledgerType())
                        && "CREDIT".equals(a.getNormalBalance())
                        && !usedAccumIds.contains(a.getId()))
                .sorted((x, y) -> x.getCode().compareTo(y.getCode()))
                .toList();
        for (GlAccount accum : orphanAccums) {
            BigDecimal glBal = nz(bookMapper.sumNetDebitByAccountCode(tenantId, entityId, accum.getCode(), asOf));
            if (glBal.signum() != 0) {
                BsReconciliationRow row = new BsReconciliationRow();
                row.setAccountId(accum.getId());
                row.setAccountCode(accum.getCode());
                row.setAccountName(accum.getName());
                row.setLedgerBookValue(BigDecimal.ZERO);
                row.setGlBalance(glBal);
                row.setDifference(glBal.negate());
                row.setMatched(false);
                allMatched = false;
                totalGl = totalGl.add(glBal);
                rows.add(row);
            }
        }

        BsReconciliationView v = new BsReconciliationView();
        v.setLegalEntityId(entityId);
        v.setPeriodId(periodId);
        v.setAsOfDate(asOf);
        v.setTotalLedgerBookValue(totalLedger);
        v.setTotalGlBalance(totalGl);
        v.setAllMatched(allMatched);
        v.setRows(rows);
        return v;
    }

    @Override
    public Beppyo16SummaryView getBeppyo16Summary(Long legalEntityId, Long periodId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlPeriod period = requirePeriod(tenantId, entityId, periodId);
        int periodMonths = GlDepreciationCalculator.countCalendarMonths(period.getStartDate(), period.getEndDate());
        BigDecimal smeCap = GlDepreciationCalculator.computeSmePeriodCap(periodMonths);
        BigDecimal smeUsed = sumSmeUsedInPeriod(tenantId, entityId, period, null);

        List<GlFixedAsset> assets = assetMapper.selectList(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .le(GlFixedAsset::getAcquisitionDate, period.getEndDate()));
        Map<Long, List<GlFixedAssetDepreciation>> deprByAsset = deprMapper.selectList(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                        .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                        .eq(GlFixedAssetDepreciation::getLegalEntityId, entityId)
                        .eq(GlFixedAssetDepreciation::getPeriodId, periodId)
                        .ne(GlFixedAssetDepreciation::getStatus, "REVERSED")
                        .orderByAsc(GlFixedAssetDepreciation::getId))
                .stream().collect(Collectors.groupingBy(GlFixedAssetDepreciation::getFixedAssetId));

        Map<Long, BigDecimal> postedBefore = sumPostedDeprBeforePeriodStart(tenantId, entityId, period.getStartDate());

        Map<String, Beppyo16Row> groups = new LinkedHashMap<>();
        groups.put("16_1_SL", newGroup("16_1_SL", "別表16(1) 定額法"));
        groups.put("16_2_DB", newGroup("16_2_DB", "別表16(2) 定率法（200%）"));
        groups.put("16_6_DEF", newGroup("16_6_DEF", "別表16(6) 繰延資産"));
        groups.put("16_7_SME", newGroup("16_7_SME", "別表16(7) 少額減価償却資産の特例"));
        groups.put("16_8_LUMP", newGroup("16_8_LUMP", "別表16(8) 一括償却資産"));

        for (GlFixedAsset a : assets) {
            if (("RETIRED".equals(a.getStatus()) || "SOLD".equals(a.getStatus()))
                    && a.getDisposalDate() != null && a.getDisposalDate().isBefore(period.getStartDate())) {
                continue;
            }
            String key = switch (a.getDepreciationTreatment()) {
                case "LUMP_SUM_3Y" -> "16_8_LUMP";
                case "SME_IMMEDIATE" -> "16_7_SME";
                case "DEFERRED_ARBITRARY" -> "16_6_DEF";
                case "NORMAL" -> "STRAIGHT_LINE".equals(a.getDepreciationMethod()) ? "16_1_SL" : "16_2_DB";
                default -> null;
            };
            if (key == null) continue;
            Beppyo16Row g = groups.get(key);
            g.setAssetCount(g.getAssetCount() + 1);
            g.setAcquisitionCostTotal(g.getAcquisitionCostTotal().add(a.getAcquisitionCost()));
            List<GlFixedAssetDepreciation> pRows = deprByAsset.getOrDefault(a.getId(), List.of());
            BigDecimal opening = pRows.isEmpty()
                    ? a.getAcquisitionCost().subtract(postedBefore.getOrDefault(a.getId(), BigDecimal.ZERO)).max(BigDecimal.ZERO)
                    : pRows.get(0).getOpeningBookValue();
            BigDecimal limit = pRows.isEmpty() ? BigDecimal.ZERO : pRows.get(pRows.size() - 1).getDepreciationLimit();
            BigDecimal amt = pRows.stream().map(d -> nz(d.getDepreciationAmount())).reduce(BigDecimal.ZERO, BigDecimal::add);
            BigDecimal closing = pRows.isEmpty() ? opening : pRows.get(pRows.size() - 1).getClosingBookValue();
            g.setOpeningBookValueTotal(g.getOpeningBookValueTotal().add(opening));
            g.setDepreciationLimitTotal(g.getDepreciationLimitTotal().add(limit));
            g.setDepreciationAmountTotal(g.getDepreciationAmountTotal().add(amt));
            g.setClosingBookValueTotal(g.getClosingBookValueTotal().add(closing));
        }

        Beppyo16SummaryView v = new Beppyo16SummaryView();
        v.setLegalEntityId(entityId);
        v.setPeriodId(periodId);
        v.setPeriodName(period.getName());
        v.setStartDate(period.getStartDate());
        v.setEndDate(period.getEndDate());
        v.setPeriodMonths(periodMonths);
        v.setSmePeriodCap(smeCap);
        v.setSmeUsedInPeriod(smeUsed);
        v.setSmeRemainingCap(smeCap.subtract(smeUsed).max(BigDecimal.ZERO));
        v.setGroups(new ArrayList<>(groups.values()));
        return v;
    }

    @Override
    public List<DeferralView> listDeferrals(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<GlDeferralSchedule> list = deferralMapper.selectList(new LambdaQueryWrapper<GlDeferralSchedule>()
                .eq(GlDeferralSchedule::getTenantId, tenantId)
                .eq(GlDeferralSchedule::getLegalEntityId, entityId)
                .orderByDesc(GlDeferralSchedule::getId));
        Map<Long, GlAccount> acctMap = loadAccountsMap(tenantId, entityId);
        return list.stream().map(s -> toDeferralView(tenantId, s, acctMap)).toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public DeferralView createDeferral(DeferralSaveRequest req) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(req.getLegalEntityId());
        requireAccount(tenantId, entityId, req.getPrepaidAccountId());
        requireAccount(tenantId, entityId, req.getExpenseAccountId());
        YearMonth startYm = YearMonth.parse(req.getStartMonth());
        YearMonth endYm = YearMonth.parse(req.getEndMonth());
        if (endYm.isBefore(startYm)) {
            throw BusinessException.of(400, "error.gl.period.invalidDateRange");
        }
        if (!GlTaxCalculator.isPositiveWholeYen(req.getTotalAmount())) {
            throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
        }
        int shortTerm = Integer.valueOf(1).equals(req.getShortTermExpenseFlag()) ? 1 : 0;
        String warning = checkShortTermConsistency(tenantId, entityId, req.getContractGroupKey(), shortTerm, null);

        GlDeferralSchedule s = new GlDeferralSchedule();
        s.setTenantId(tenantId);
        s.setLegalEntityId(entityId);
        s.setName(req.getName().trim());
        s.setSourceEntryId(req.getSourceEntryId());
        s.setPrepaidAccountId(req.getPrepaidAccountId());
        s.setExpenseAccountId(req.getExpenseAccountId());
        s.setTotalAmount(req.getTotalAmount().setScale(0, RoundingMode.UNNECESSARY));
        s.setStartMonth(startYm.toString());
        s.setEndMonth(endYm.toString());
        s.setPaymentDate(req.getPaymentDate());
        s.setShortTermExpenseFlag(shortTerm);
        s.setContractGroupKey(blankToNull(req.getContractGroupKey()));
        s.setConsistencyWarningNote(warning);
        s.setStatus(shortTerm == 1 ? "COMPLETED" : "ACTIVE");
        s.setNote(blankToNull(req.getNote()));
        s.setCreatedBy(scopeService.currentUserId());
        s.setUpdatedBy(scopeService.currentUserId());
        s.setVersion(0);
        s.setDeletedFlag(0);
        deferralMapper.insert(s);

        if (shortTerm == 0) {
            List<DeferralMonthItem> plan = GlDepreciationCalculator.buildMonthlyDeferralPlan(
                    s.getTotalAmount(), startYm, endYm);
            for (DeferralMonthItem item : plan) {
                GlDeferralScheduleLine line = new GlDeferralScheduleLine();
                line.setTenantId(tenantId);
                line.setScheduleId(s.getId());
                line.setWorkMonth(item.workMonth());
                line.setAmount(item.amount());
                line.setRemainingAfter(item.remainingAfter());
                line.setStatus("PLANNED");
                deferralLineMapper.insert(line);
            }
        }
        return toDeferralView(tenantId, s, loadAccountsMap(tenantId, entityId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DeferralView updateDeferral(Long id, DeferralSaveRequest req) {
        String tenantId = scopeService.requireTenantId();
        // 振替の下書き作成と直列にする（GL-R21）
        GlDeferralSchedule s = deferralMapper.selectByIdForUpdate(id, tenantId);
        if (s == null || Integer.valueOf(1).equals(s.getDeletedFlag())) {
            throw BusinessException.of(404, "error.gl.deferral.notFound");
        }
        scopeService.assertEntityAccess(s.getTenantId(), s.getLegalEntityId());
        if (req.getVersion() != null && !Objects.equals(s.getVersion(), req.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        Long entityId = s.getLegalEntityId();
        requireAccount(tenantId, entityId, req.getPrepaidAccountId());
        requireAccount(tenantId, entityId, req.getExpenseAccountId());
        YearMonth startYm = YearMonth.parse(req.getStartMonth());
        YearMonth endYm = YearMonth.parse(req.getEndMonth());
        if (endYm.isBefore(startYm)) {
            throw BusinessException.of(400, "error.gl.period.invalidDateRange");
        }
        if (!GlTaxCalculator.isPositiveWholeYen(req.getTotalAmount())) {
            throw BusinessException.of(400, "error.gl.entry.amountMustBePositiveYen");
        }
        BigDecimal totalYen = req.getTotalAmount().setScale(0, RoundingMode.UNNECESSARY);
        int shortTerm = Integer.valueOf(1).equals(req.getShortTermExpenseFlag()) ? 1 : 0;

        boolean coreChanged = !Objects.equals(s.getPrepaidAccountId(), req.getPrepaidAccountId())
                || !Objects.equals(s.getExpenseAccountId(), req.getExpenseAccountId())
                || s.getTotalAmount().compareTo(totalYen) != 0
                || !Objects.equals(s.getStartMonth(), startYm.toString())
                || !Objects.equals(s.getEndMonth(), endYm.toString())
                || !Objects.equals(s.getShortTermExpenseFlag(), shortTerm)
                || !Objects.equals(s.getPaymentDate(), req.getPaymentDate());
        long activeLines = deferralLineMapper.selectCount(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                .eq(GlDeferralScheduleLine::getScheduleId, id)
                .in(GlDeferralScheduleLine::getStatus, List.of("DRAFT", "POSTED")));
        if (activeLines > 0 && coreChanged) {
            throw BusinessException.of(409, "error.gl.deferral.hasActiveLinesCannotChangeCore");
        }

        String warning = checkShortTermConsistency(tenantId, entityId, req.getContractGroupKey(), shortTerm, id);
        String nextStatus = coreChanged ? (shortTerm == 1 ? "COMPLETED" : "ACTIVE") : s.getStatus();
        int updated = deferralMapper.update(null, new UpdateWrapper<GlDeferralSchedule>()
                .eq("id", id)
                .eq("tenant_id", tenantId)
                .eq("version", s.getVersion())
                .set("name", req.getName().trim())
                .set("prepaid_account_id", req.getPrepaidAccountId())
                .set("expense_account_id", req.getExpenseAccountId())
                .set("total_amount", totalYen)
                .set("start_month", startYm.toString())
                .set("end_month", endYm.toString())
                .set("payment_date", req.getPaymentDate())
                .set("short_term_expense_flag", shortTerm)
                .set("contract_group_key", blankToNull(req.getContractGroupKey()))
                .set("consistency_warning_note", warning)
                .set("status", nextStatus)
                .set("note", blankToNull(req.getNote()))
                .set("updated_by", scopeService.currentUserId())
                .setSql("version = version + 1"));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if (coreChanged && activeLines == 0) {
            deferralLineMapper.delete(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                    .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                    .eq(GlDeferralScheduleLine::getScheduleId, id));
            if (shortTerm == 0) {
                List<DeferralMonthItem> plan = GlDepreciationCalculator.buildMonthlyDeferralPlan(totalYen, startYm, endYm);
                for (DeferralMonthItem item : plan) {
                    GlDeferralScheduleLine line = new GlDeferralScheduleLine();
                    line.setTenantId(tenantId);
                    line.setScheduleId(id);
                    line.setWorkMonth(item.workMonth());
                    line.setAmount(item.amount());
                    line.setRemainingAfter(item.remainingAfter());
                    line.setStatus("PLANNED");
                    deferralLineMapper.insert(line);
                }
            }
        }
        GlDeferralSchedule reloaded = deferralMapper.selectById(id);
        return toDeferralView(tenantId, reloaded, loadAccountsMap(tenantId, entityId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public void deleteDeferral(Long id) {
        String tenantId = scopeService.requireTenantId();
        // 振替の下書き作成と直列にする（GL-R21）
        GlDeferralSchedule s = deferralMapper.selectByIdForUpdate(id, tenantId);
        if (s == null || Integer.valueOf(1).equals(s.getDeletedFlag())) {
            throw BusinessException.of(404, "error.gl.deferral.notFound");
        }
        scopeService.assertEntityAccess(s.getTenantId(), s.getLegalEntityId());
        long posted = deferralLineMapper.selectCount(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                .eq(GlDeferralScheduleLine::getScheduleId, id)
                .eq(GlDeferralScheduleLine::getStatus, "POSTED"));
        if (posted > 0) {
            throw BusinessException.of(409, "error.gl.deferral.hasPostedCannotDelete");
        }
        // GL-R21: 振替の下書きを残したまま予定を消すと、台帳に無い下書きが確定できてしまう
        long drafts = deferralLineMapper.selectCount(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                .eq(GlDeferralScheduleLine::getScheduleId, id)
                .eq(GlDeferralScheduleLine::getStatus, "DRAFT"));
        if (drafts > 0) {
            throw BusinessException.of(409, "error.gl.deferral.hasDraftCannotDelete");
        }
        deferralMapper.deleteById(id);
    }

    @Override
    @Transactional(rollbackFor = Exception.class, isolation = org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public DeferralDraftRunResult generateDeferralDrafts(Long legalEntityId, String workMonth) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        YearMonth ym = YearMonth.parse(workMonth);
        LocalDate txDate = ym.atEndOfMonth();

        List<GlDeferralSchedule> schedules = deferralMapper.selectList(new LambdaQueryWrapper<GlDeferralSchedule>()
                .eq(GlDeferralSchedule::getTenantId, tenantId)
                .eq(GlDeferralSchedule::getLegalEntityId, entityId)
                .eq(GlDeferralSchedule::getStatus, "ACTIVE"));

        int created = 0;
        int skipped = 0;
        List<Long> draftIds = new ArrayList<>();
        for (GlDeferralSchedule candidate : schedules) {
            // GL-R08: 予定 → 予定の行の順に lock してから PLANNED を確かめる
            GlDeferralSchedule s = deferralMapper.selectByIdForUpdate(candidate.getId(), tenantId);
            if (s == null || !"ACTIVE".equals(s.getStatus())) continue;
            GlDeferralScheduleLine l = deferralLineMapper.selectByMonthForUpdate(tenantId, s.getId(), ym.toString());
            if (l == null) continue;
            if (!"PLANNED".equals(l.getStatus()) || l.getAmount().signum() <= 0) {
                skipped++;
                continue;
            }
            DraftSaveRequest dr = new DraftSaveRequest();
            dr.setLegalEntityId(entityId);
            dr.setTransactionDate(txDate);
            dr.setEntryType("NORMAL");
            dr.setSummary("前払費用振替(" + ym + "): " + s.getName());
            dr.setLines(List.of(
                    line("DEBIT", s.getExpenseAccountId(), l.getAmount(), "NONE", null, null, "OUT_OF_SCOPE", "前払費用振替"),
                    line("CREDIT", s.getPrepaidAccountId(), l.getAmount(), "NONE", null, null, "OUT_OF_SCOPE", "前払費用取崩")
            ));
            DraftView createdDraft = entryService.createDraftWithSource(dr, GlEntryService.SRC_DEFERRAL_TRANSFER,
                    s.getId(), "DEFERRAL:" + ym);
            requireOneRow(deferralLineMapper.update(null, new UpdateWrapper<GlDeferralScheduleLine>()
                    .eq("id", l.getId())
                    .eq("tenant_id", tenantId)
                    .eq("status", "PLANNED")
                    .set("draft_id", createdDraft.getId())
                    .set("status", "DRAFT")));
            created++;
            draftIds.add(createdDraft.getId());
        }
        DeferralDraftRunResult res = new DeferralDraftRunResult();
        res.setWorkMonth(ym.toString());
        res.setCreatedCount(created);
        res.setSkippedCount(skipped);
        res.setCreatedDraftIds(draftIds);
        return res;
    }

    /** 画面と同じ名前。帳票は日本語で固定し、知らない値はそのまま出す（#1884）。 */
    private String label(String group, String code) {
        return code == null ? "" : messageSource.getMessage("gl.fa.js." + group + "." + code, null, code,
                java.util.Locale.JAPANESE);
    }

    /** 帳票に出す年数。任意償却の繰延資産は、償却額の計算に使う繰延の償却年数（画面の一覧と同じ。#1888）。 */
    private static Integer displayYears(FixedAssetView a) {
        if ("DEFERRED_ARBITRARY".equals(a.getDepreciationTreatment())) {
            return a.getDeferredAmortYears();
        }
        return "DEFERRED".equals(a.getAssetKind()) && !"NORMAL".equals(a.getDepreciationTreatment())
                ? null : a.getUsefulLifeYears();
    }

    private static String categoryLabel(String code) {
        return switch (code == null ? "" : code) {
            case "TOOLS_EQUIPMENT" -> "工具器具備品";
            case "SOFTWARE" -> "ソフトウェア";
            case "FACILITIES" -> "建物附属設備";
            case "FOUNDING_COST" -> "創立費";
            case "OPENING_COST" -> "開業費";
            case "OTHER" -> "その他";
            default -> code == null ? "" : code;
        };
    }

    @Override
    public void writeFixedAssetCsv(Long legalEntityId, Long periodId, String encoding, OutputStream out) throws IOException {
        List<FixedAssetView> assets = listAssets(legalEntityId);
        boolean sjis = "sjis".equalsIgnoreCase(encoding) || "shift-jis".equalsIgnoreCase(encoding) || "ms932".equalsIgnoreCase(encoding);
        BufferedWriter w = new BufferedWriter(new OutputStreamWriter(out, sjis ? MS932 : StandardCharsets.UTF_8));
        if (!sjis) w.write(CsvUtils.UTF8_BOM);
        CsvUtils.appendLine(w, "管理番号", "資産名", "区分", "種類", "取得日", "供用開始日",
                "取得価額", "累計償却額", "現在簿価", "償却扱い", "償却方法", "耐用年数", "状態", "設置場所");
        for (FixedAssetView a : assets) {
            CsvUtils.appendLine(w, a.getAssetCode(), a.getName(), label("kind", a.getAssetKind()), categoryLabel(a.getAssetCategory()),
                    a.getAcquisitionDate() == null ? "" : a.getAcquisitionDate().toString(),
                    a.getInServiceDate() == null ? "" : a.getInServiceDate().toString(),
                    nz(a.getAcquisitionCost()).toPlainString(),
                    nz(a.getAccumulatedDepreciation()).toPlainString(),
                    nz(a.getCurrentBookValue()).toPlainString(),
                    label("treatment", a.getDepreciationTreatment()), label("method", a.getDepreciationMethod()),
                    displayYears(a) == null ? "" : String.valueOf(displayYears(a)),
                    label("status", a.getStatus()), a.getLocation() == null ? "" : a.getLocation());
        }
        w.flush();
    }

    @Override
    public byte[] buildFixedAssetPdf(Long legalEntityId, Long periodId) {
        List<FixedAssetView> assets = listAssets(legalEntityId);
        String entityName = scopeService.allowedLegalEntities().stream()
                .filter(e -> Objects.equals(e.legalEntityId(), legalEntityId))
                .map(GlScopeService.LegalEntityOption::name).findFirst().orElse("法人 #" + legalEntityId);
        try (ByteArrayOutputStream baos = new ByteArrayOutputStream()) {
            BaseFont bf = pdfFontUtils.resolveCjkFont();
            Font titleFont = new Font(bf, 13, Font.BOLD);
            Font hdrFont = new Font(bf, 8, Font.BOLD);
            Font cellFont = new Font(bf, 7.5f, Font.NORMAL);
            Document doc = new Document(PageSize.A4.rotate(), 24, 24, 28, 28);
            PdfWriter.getInstance(doc, baos).setPageEvent(new com.ses.service.gl.GlPdfPageNumber(bf,
                    entityName + " / 固定資産・繰延資産台帳"));
            doc.open();
            Paragraph title = new Paragraph("固定資産・繰延資産台帳（" + entityName + "）", titleFont);
            title.setAlignment(Element.ALIGN_CENTER);
            title.setSpacingAfter(8f);
            doc.add(title);
            PdfPTable t = new PdfPTable(new float[]{1.1f, 2.2f, 1.0f, 1.1f, 1.1f, 1.1f, 1.1f, 1.1f, 1.2f, 0.8f, 0.9f});
            t.setWidthPercentage(100);
            t.setHeaderRows(1);
            for (String h : new String[]{"番号", "資産名", "区分", "取得日", "供用日", "取得価額", "累計償却額", "期末簿価", "償却方法", "年数", "状態"}) {
                PdfPCell c = new PdfPCell(new Phrase(h, hdrFont));
                c.setBackgroundColor(new Color(235, 238, 242));
                c.setHorizontalAlignment(Element.ALIGN_CENTER);
                c.setPadding(3f);
                t.addCell(c);
            }
            for (FixedAssetView a : assets) {
                addCell(t, cellFont, a.getAssetCode(), Element.ALIGN_LEFT);
                addCell(t, cellFont, a.getName(), Element.ALIGN_LEFT);
                addCell(t, cellFont, label("kind", a.getAssetKind()), Element.ALIGN_CENTER);
                addCell(t, cellFont, String.valueOf(a.getAcquisitionDate()), Element.ALIGN_CENTER);
                addCell(t, cellFont, String.valueOf(a.getInServiceDate()), Element.ALIGN_CENTER);
                addCell(t, cellFont, yen(a.getAcquisitionCost()), Element.ALIGN_RIGHT);
                addCell(t, cellFont, yen(a.getAccumulatedDepreciation()), Element.ALIGN_RIGHT);
                addCell(t, cellFont, yen(a.getCurrentBookValue()), Element.ALIGN_RIGHT);
                addCell(t, cellFont, label("method", a.getDepreciationMethod()), Element.ALIGN_CENTER);
                addCell(t, cellFont, displayYears(a) == null ? "—" : displayYears(a) + "年", Element.ALIGN_CENTER);
                addCell(t, cellFont, label("status", a.getStatus()), Element.ALIGN_CENTER);
            }
            doc.add(t);
            doc.close();
            return baos.toByteArray();
        } catch (Exception e) {
            throw new IllegalStateException("固定資産台帳PDFの生成に失敗しました", e);
        }
    }

    // ------------------------------------------------------------ GlDraftLifecycleListener

    @Override
    public void beforeDraftUpdated(String tenantId, Long draftId) {
        long linkedDepr = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getDraftId, draftId));
        long linkedDisp = assetMapper.selectCount(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getDisposalDraftId, draftId));
        long linkedDef = deferralLineMapper.selectCount(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                .eq(GlDeferralScheduleLine::getDraftId, draftId));
        if (linkedDepr > 0 || linkedDisp > 0 || linkedDef > 0) {
            throw BusinessException.of(409, "error.gl.fixedAsset.linkedDraftCannotEdit");
        }
    }

    @Override
    public void onDraftPosted(String tenantId, Long draftId, GlEntry entry) {
        // 償却下書き確定
        GlFixedAssetDepreciation depr = deprMapper.selectOne(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getDraftId, draftId));
        if (depr != null) {
            if (entry.getTotalDebit() == null || entry.getTotalDebit().compareTo(nz(depr.getDepreciationAmount())) != 0) {
                throw BusinessException.of(409, "error.gl.fixedAsset.linkedDraftAmountMismatch");
            }
            depr.setEntryId(entry.getId());
            depr.setStatus("POSTED");
            requireOneRow(deprMapper.updateById(depr));
            GlFixedAsset asset = assetMapper.selectById(depr.getFixedAssetId());
            if (asset != null && depr.getClosingBookValue() != null
                    && depr.getClosingBookValue().compareTo(nz(asset.getResidualValue())) <= 0
                    && "ACTIVE".equals(asset.getStatus())) {
                asset.setStatus("FULLY_DEPRECIATED");
                requireOneRow(assetMapper.updateById(asset));
            }
        }
        // 除売却下書き確定
        GlFixedAsset disposed = assetMapper.selectOne(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getDisposalDraftId, draftId));
        if (disposed != null) {
            // 低4: 期中償却が未確定・削除・取消済のまま除売却下書きを確定させない
            if (disposed.getDisposalDate() != null) {
                GlPeriod dispPeriod = periodMapper.selectByDate(tenantId, disposed.getLegalEntityId(), disposed.getDisposalDate());
                if (dispPeriod != null) {
                    long unpostedDispDepr = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                            .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                            .eq(GlFixedAssetDepreciation::getFixedAssetId, disposed.getId())
                            .eq(GlFixedAssetDepreciation::getPeriodId, dispPeriod.getId())
                            .eq(GlFixedAssetDepreciation::getRunScope, "DISPOSAL")
                            .eq(GlFixedAssetDepreciation::getStatus, "DRAFT"));
                    if (unpostedDispDepr > 0) {
                        throw BusinessException.of(409, "error.gl.fixedAsset.disposalDeprNotPosted");
                    }
                }
            }
            BigDecimal currentPostedAccum = deprMapper.selectList(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                            .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                            .eq(GlFixedAssetDepreciation::getFixedAssetId, disposed.getId())
                            .eq(GlFixedAssetDepreciation::getStatus, "POSTED"))
                    .stream()
                    .map(d -> nz(d.getDepreciationAmount()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add);
            List<GlLine> entryLines = bookMapper.selectLinesByEntryIds(tenantId, List.of(entry.getId()));
            if ("INDIRECT".equals(disposed.getPostingMode()) && disposed.getAccumDeprAccountId() != null) {
                BigDecimal entryAccumDebit = entryLines.stream()
                        .filter(l -> "DEBIT".equals(l.getSide()) && Objects.equals(l.getAccountId(), disposed.getAccumDeprAccountId()))
                        .map(l -> nz(l.getAmount()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                if (entryAccumDebit.compareTo(currentPostedAccum) != 0) {
                    throw BusinessException.of(409, "error.gl.fixedAsset.disposalDeprNotPosted");
                }
            } else if ("DIRECT".equals(disposed.getPostingMode()) && depr == null) {
                BigDecimal expectedBookVal = disposed.getAcquisitionCost().subtract(currentPostedAccum).max(BigDecimal.ZERO);
                BigDecimal entryAssetCredit = entryLines.stream()
                        .filter(l -> "CREDIT".equals(l.getSide()) && Objects.equals(l.getAccountId(), disposed.getAccountId()))
                        .map(l -> nz(l.getAmount()))
                        .reduce(BigDecimal.ZERO, BigDecimal::add);
                if (entryAssetCredit.compareTo(expectedBookVal) != 0) {
                    throw BusinessException.of(409, "error.gl.fixedAsset.disposalDeprNotPosted");
                }
            }
            disposed.setDisposalEntryId(entry.getId());
            disposed.setStatus("SALE".equals(disposed.getDisposalType()) ? "SOLD" : "RETIRED");
            GlFixedAsset beforeDisposal = assetMapper.selectById(disposed.getId());
            requireOneRow(assetMapper.updateById(disposed));
            recordAssetHistory(beforeDisposal, disposed.getId());
        }
        // 前払費用振替下書き確定
        GlDeferralScheduleLine dLine = deferralLineMapper.selectOne(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                .eq(GlDeferralScheduleLine::getDraftId, draftId));
        if (dLine != null) {
            if (entry.getTotalDebit() == null || entry.getTotalDebit().compareTo(nz(dLine.getAmount())) != 0) {
                throw BusinessException.of(409, "error.gl.fixedAsset.linkedDraftAmountMismatch");
            }
            dLine.setEntryId(entry.getId());
            dLine.setStatus("POSTED");
            requireOneRow(deferralLineMapper.updateById(dLine));
            long remaining = deferralLineMapper.selectCount(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                    .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                    .eq(GlDeferralScheduleLine::getScheduleId, dLine.getScheduleId())
                    .ne(GlDeferralScheduleLine::getStatus, "POSTED")
                    .ne(GlDeferralScheduleLine::getStatus, "SKIPPED"));
            if (remaining == 0) {
                deferralMapper.update(null, new UpdateWrapper<GlDeferralSchedule>()
                        .eq("id", dLine.getScheduleId())
                        .eq("tenant_id", tenantId)
                        .set("status", "COMPLETED"));
            }
        }
    }

    @Override
    public void onDraftDeleted(String tenantId, Long draftId) {
        deprMapper.update(null, new UpdateWrapper<GlFixedAssetDepreciation>()
                .eq("tenant_id", tenantId)
                .eq("draft_id", draftId)
                .eq("status", "DRAFT")
                .set("status", "REVERSED")
                .set("draft_id", null));
        assetMapper.update(null, new UpdateWrapper<GlFixedAsset>()
                .eq("tenant_id", tenantId)
                .eq("disposal_draft_id", draftId)
                .isNull("disposal_entry_id")
                .set("disposal_draft_id", null)
                .set("disposal_date", null)
                .set("disposal_type", null)
                .set("sale_price_excl_tax", null)
                .set("sale_tax_code", null)
                .set("sale_tax_amount", null));
        deferralLineMapper.update(null, new UpdateWrapper<GlDeferralScheduleLine>()
                .eq("tenant_id", tenantId)
                .eq("draft_id", draftId)
                .eq("status", "DRAFT")
                .set("status", "PLANNED")
                .set("draft_id", null));
    }

    /** 台帳につながった仕訳か。専用の source_type を付ける前に作った仕訳（MANUAL）も止めるため台帳側から見る（GL-R12）。 */
    @Override
    public boolean isLinkedToLedger(String tenantId, Long entryId) {
        return deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                        .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                        .eq(GlFixedAssetDepreciation::getEntryId, entryId)) > 0
                || assetMapper.selectCount(new LambdaQueryWrapper<GlFixedAsset>()
                        .eq(GlFixedAsset::getTenantId, tenantId)
                        .eq(GlFixedAsset::getDisposalEntryId, entryId)) > 0
                || deferralLineMapper.selectCount(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                        .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                        .eq(GlDeferralScheduleLine::getEntryId, entryId)) > 0;
    }

    @Override
    public void onEntryReversed(String tenantId, GlEntry original, GlEntry reversal) {
        GlFixedAssetDepreciation depr = deprMapper.selectOne(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getEntryId, original.getId()));
        if (depr != null) {
            depr.setStatus("REVERSED");
            requireOneRow(deprMapper.updateById(depr));
            GlFixedAsset asset = assetMapper.selectById(depr.getFixedAssetId());
            if (asset != null && "FULLY_DEPRECIATED".equals(asset.getStatus())) {
                asset.setStatus("ACTIVE");
                requireOneRow(assetMapper.updateById(asset));
            }
        }
        GlFixedAsset disposed = assetMapper.selectOne(new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getDisposalEntryId, original.getId()));
        if (disposed != null) {
            assetMapper.update(null, new UpdateWrapper<GlFixedAsset>()
                    .eq("id", disposed.getId())
                    .eq("tenant_id", tenantId)
                    .set("status", "ACTIVE")
                    .set("disposal_entry_id", null)
                    .set("disposal_draft_id", null)
                    .set("disposal_date", null)
                    .set("disposal_type", null)
                    .set("sale_price_excl_tax", null)
                    .set("sale_tax_code", null)
                    .set("sale_tax_amount", null)
                    .setSql("version = version + 1"));
            recordAssetHistory(disposed, disposed.getId());
        }
        GlDeferralScheduleLine dLine = deferralLineMapper.selectOne(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                .eq(GlDeferralScheduleLine::getEntryId, original.getId()));
        if (dLine != null) {
            deferralLineMapper.update(null, new UpdateWrapper<GlDeferralScheduleLine>()
                    .eq("id", dLine.getId())
                    .eq("tenant_id", tenantId)
                    .set("status", "PLANNED")
                    .set("entry_id", null)
                    .set("draft_id", null));
            deferralMapper.update(null, new UpdateWrapper<GlDeferralSchedule>()
                    .eq("id", dLine.getScheduleId())
                    .eq("tenant_id", tenantId)
                    .set("status", "ACTIVE"));
        }
    }

    // ------------------------------------------------------------ helpers

    /** 資産の行を FOR UPDATE で取り、待っている間に変わった内容を読む。 */
    private GlFixedAsset lockAsset(String tenantId, Long id) {
        requireAsset(id);
        GlFixedAsset locked = assetMapper.selectByIdForUpdate(id, tenantId);
        if (locked == null) {
            throw BusinessException.of(404, "error.gl.fixedAsset.notFound");
        }
        return locked;
    }

    /** 版や状態の条件に合わず 0 件になった更新を成功にしない（GL-R17）。下書きごと巻き戻す。 */
    private static void requireOneRow(int updated) {
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
    }

    /**
     * 少額減価償却資産の特例は期ごとに合計の上限がある。同時に 2 件保存して超えないよう、
     * 期の行で直列にしてから合計する（GL-R17。lock の順は期 → 資産）。
     */
    private void lockSmeLimit(String tenantId, Long entityId, FixedAssetSaveRequest req) {
        if (!"SME_IMMEDIATE".equals(req.getDepreciationTreatment())) {
            return;
        }
        LocalDate refDate = req.getInServiceDate() != null ? req.getInServiceDate() : req.getAcquisitionDate();
        GlPeriod period = refDate == null ? null : periodMapper.selectByDate(tenantId, entityId, refDate);
        if (period != null) {
            periodMapper.selectByIdForUpdate(period.getId(), tenantId);
        }
    }

    private BigDecimal sumSmeUsedInPeriod(String tenantId, Long entityId, GlPeriod period, Long excludeAssetId) {
        LambdaQueryWrapper<GlFixedAsset> q = new LambdaQueryWrapper<GlFixedAsset>()
                .eq(GlFixedAsset::getTenantId, tenantId)
                .eq(GlFixedAsset::getLegalEntityId, entityId)
                .eq(GlFixedAsset::getDepreciationTreatment, "SME_IMMEDIATE")
                .ge(GlFixedAsset::getInServiceDate, period.getStartDate())
                .le(GlFixedAsset::getInServiceDate, period.getEndDate());
        if (excludeAssetId != null) {
            q.ne(GlFixedAsset::getId, excludeAssetId);
        }
        return assetMapper.selectList(q).stream()
                .map(a -> nz(a.getAcquisitionCost()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private String checkShortTermConsistency(String tenantId, Long entityId, String groupKey, int newFlag, Long excludeId) {
        if (groupKey == null || groupKey.isBlank()) return null;
        LambdaQueryWrapper<GlDeferralSchedule> q = new LambdaQueryWrapper<GlDeferralSchedule>()
                .eq(GlDeferralSchedule::getTenantId, tenantId)
                .eq(GlDeferralSchedule::getLegalEntityId, entityId)
                .eq(GlDeferralSchedule::getContractGroupKey, groupKey.trim())
                .orderByDesc(GlDeferralSchedule::getId)
                .last("LIMIT 1");
        if (excludeId != null) q.ne(GlDeferralSchedule::getId, excludeId);
        GlDeferralSchedule prev = deferralMapper.selectOne(q);
        if (prev != null && !Objects.equals(prev.getShortTermExpenseFlag(), newFlag)) {
            return "同一契約グループの前回の扱い（"
                    + (Integer.valueOf(1).equals(prev.getShortTermExpenseFlag()) ? "短期前払費用・一括損金" : "月次按分")
                    + "）と異なります。毎期継続適用が要件です（No.5380）。";
        }
        return null;
    }

    private Map<Long, BigDecimal> sumPostedDeprBeforePeriodStart(String tenantId, Long entityId, LocalDate periodStart) {
        Set<Long> periodIds = periodMapper.selectList(new LambdaQueryWrapper<GlPeriod>()
                        .eq(GlPeriod::getTenantId, tenantId)
                        .eq(GlPeriod::getLegalEntityId, entityId)
                        .lt(GlPeriod::getEndDate, periodStart))
                .stream().map(GlPeriod::getId).collect(Collectors.toSet());
        if (periodIds.isEmpty()) return Map.of();
        List<GlFixedAssetDepreciation> posted = deprMapper.selectList(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getLegalEntityId, entityId)
                .eq(GlFixedAssetDepreciation::getStatus, "POSTED")
                .in(GlFixedAssetDepreciation::getPeriodId, periodIds));
        Map<Long, BigDecimal> map = new HashMap<>();
        for (GlFixedAssetDepreciation d : posted) {
            map.merge(d.getFixedAssetId(), nz(d.getDepreciationAmount()), BigDecimal::add);
        }
        return map;
    }

    private Map<Long, BigDecimal> sumPostedDeprByAssetThroughPeriod(String tenantId, Long entityId, LocalDate asOf) {
        Set<Long> periodIds = periodMapper.selectList(new LambdaQueryWrapper<GlPeriod>()
                        .eq(GlPeriod::getTenantId, tenantId)
                        .eq(GlPeriod::getLegalEntityId, entityId)
                        .le(GlPeriod::getStartDate, asOf))
                .stream().map(GlPeriod::getId).collect(Collectors.toSet());
        if (periodIds.isEmpty()) return Map.of();
        List<GlFixedAssetDepreciation> posted = deprMapper.selectList(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getLegalEntityId, entityId)
                .eq(GlFixedAssetDepreciation::getStatus, "POSTED")
                .in(GlFixedAssetDepreciation::getPeriodId, periodIds));
        Map<Long, BigDecimal> map = new HashMap<>();
        for (GlFixedAssetDepreciation d : posted) {
            map.merge(d.getFixedAssetId(), nz(d.getDepreciationAmount()), BigDecimal::add);
        }
        return map;
    }

    /** 画面に返す文言を、利用者の言語で組み立てる。数は桁区切りを付けずにそのまま出す。 */
    private String msg(String key, Object... args) {
        return messageSource.getMessage(key, java.util.Arrays.stream(args).map(String::valueOf).toArray(),
                org.springframework.context.i18n.LocaleContextHolder.getLocale());
    }

    private GlFixedAssetDepreciation findActiveRunRecord(String tenantId, Long assetId, Long periodId,
                                                         String runScope, String targetKey) {
        return deprMapper.selectOne(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, assetId)
                .eq(GlFixedAssetDepreciation::getPeriodId, periodId)
                .eq(GlFixedAssetDepreciation::getRunScope, runScope)
                .eq(GlFixedAssetDepreciation::getTargetMonthKey, targetKey)
                .ne(GlFixedAssetDepreciation::getStatus, "REVERSED"));
    }

    private String findSkipConflict(String tenantId, GlFixedAsset a, Long periodId, String runScope) {
        if (a.getDisposalDraftId() != null) {
            return msg("gl.fixedAsset.skip.disposing");
        }
        long activeDisposalDepr = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, a.getId())
                .eq(GlFixedAssetDepreciation::getPeriodId, periodId)
                .eq(GlFixedAssetDepreciation::getRunScope, "DISPOSAL")
                .ne(GlFixedAssetDepreciation::getStatus, "REVERSED"));
        if (activeDisposalDepr > 0) {
            return msg("gl.fixedAsset.skip.disposalExists");
        }
        long pendingDrafts = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, a.getId())
                .eq(GlFixedAssetDepreciation::getStatus, "DRAFT"));
        if (pendingDrafts > 0) {
            return msg("gl.fixedAsset.skip.draftExists");
        }
        if ("MONTHLY".equals(runScope)) {
            long activeYearEnd = deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                    .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                    .eq(GlFixedAssetDepreciation::getFixedAssetId, a.getId())
                    .eq(GlFixedAssetDepreciation::getPeriodId, periodId)
                    .eq(GlFixedAssetDepreciation::getRunScope, "YEAR_END")
                    .ne(GlFixedAssetDepreciation::getStatus, "REVERSED"));
            if (activeYearEnd > 0) {
                return msg("gl.fixedAsset.skip.yearEndExists");
            }
        }
        return null;
    }

    private boolean hasNonReversedDepreciation(String tenantId, Long assetId) {
        return deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, assetId)
                .ne(GlFixedAssetDepreciation::getStatus, "REVERSED")) > 0;
    }

    private static String resolveEffectivePostingMode(FixedAssetSaveRequest req) {
        String postingMode = req.getPostingMode();
        if (postingMode == null || postingMode.isBlank()) {
            postingMode = ("TANGIBLE".equals(req.getAssetKind()) && req.getAccumDeprAccountId() != null)
                    ? "INDIRECT" : "DIRECT";
        }
        if ("DEFERRED".equals(req.getAssetKind()) || "INTANGIBLE".equals(req.getAssetKind())
                || req.getAccumDeprAccountId() == null) {
            postingMode = "DIRECT";
        }
        return postingMode;
    }

    private boolean hasPostedDepreciation(String tenantId, Long assetId) {
        return deprMapper.selectCount(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .eq(GlFixedAssetDepreciation::getFixedAssetId, assetId)
                .eq(GlFixedAssetDepreciation::getStatus, "POSTED")) > 0;
    }

    private Long resolveCreditAccountId(GlFixedAsset a) {
        return ("INDIRECT".equals(a.getPostingMode()) && a.getAccumDeprAccountId() != null)
                ? a.getAccumDeprAccountId() : a.getAccountId();
    }

    private GlFixedAsset requireAsset(Long id) {
        GlFixedAsset a = assetMapper.selectById(id);
        if (a == null || Integer.valueOf(1).equals(a.getDeletedFlag())) {
            throw BusinessException.of(404, "error.gl.fixedAsset.notFound");
        }
        scopeService.assertEntityAccess(a.getTenantId(), a.getLegalEntityId());
        return a;
    }

    private GlPeriod requirePeriod(String tenantId, Long entityId, Long periodId) {
        GlPeriod p = periodMapper.selectById(periodId);
        if (p == null || !Objects.equals(tenantId, p.getTenantId()) || !Objects.equals(entityId, p.getLegalEntityId())) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        return p;
    }

    private GlAccount requireAccount(String tenantId, Long entityId, Long accountId) {
        GlAccount a = accountMapper.selectById(accountId);
        if (a == null || !Objects.equals(tenantId, a.getTenantId()) || !Objects.equals(entityId, a.getLegalEntityId())) {
            throw BusinessException.of(404, "error.gl.account.notFound");
        }
        return a;
    }

    private Map<Long, GlAccount> loadAccountsMap(String tenantId, Long entityId) {
        return accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                        .eq(GlAccount::getTenantId, tenantId)
                        .eq(GlAccount::getLegalEntityId, entityId))
                .stream().collect(Collectors.toMap(GlAccount::getId, x -> x));
    }

    private Map<String, GlAccount> loadAccountsByCode(String tenantId, Long entityId) {
        return accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                        .eq(GlAccount::getTenantId, tenantId)
                        .eq(GlAccount::getLegalEntityId, entityId))
                .stream().collect(Collectors.toMap(GlAccount::getCode, x -> x, (a, b) -> a));
    }

    private static GlAccount requireByCode(Map<String, GlAccount> byCode, String code) {
        GlAccount a = byCode.get(code);
        if (a == null) {
            throw BusinessException.of(400, "error.gl.account.notFound");
        }
        return a;
    }

    private List<FixedAssetView> toAssetViews(String tenantId, Long entityId, List<GlFixedAsset> assets) {
        if (assets.isEmpty()) return List.of();
        Map<Long, GlAccount> acctMap = loadAccountsMap(tenantId, entityId);
        List<Long> ids = assets.stream().map(GlFixedAsset::getId).toList();
        Map<Long, BigDecimal> postedSum = new HashMap<>();
        Set<Long> hasPostedSet = new HashSet<>();
        for (GlFixedAssetDepreciation d : deprMapper.selectList(new LambdaQueryWrapper<GlFixedAssetDepreciation>()
                .eq(GlFixedAssetDepreciation::getTenantId, tenantId)
                .in(GlFixedAssetDepreciation::getFixedAssetId, ids)
                .eq(GlFixedAssetDepreciation::getStatus, "POSTED"))) {
            postedSum.merge(d.getFixedAssetId(), nz(d.getDepreciationAmount()), BigDecimal::add);
            hasPostedSet.add(d.getFixedAssetId());
        }
        Set<Long> mIds = assets.stream().map(GlFixedAsset::getMAssetId).filter(Objects::nonNull).collect(Collectors.toSet());
        Map<Long, String> mTagMap = new HashMap<>();
        if (!mIds.isEmpty()) {
            for (Asset ma : mAssetMapper.selectBatchIds(mIds)) {
                mTagMap.put(ma.getId(), ma.getAssetTag());
            }
        }
        return assets.stream().map(a -> {
            BigDecimal accum = postedSum.getOrDefault(a.getId(), BigDecimal.ZERO);
            BigDecimal bookVal = a.getAcquisitionCost().subtract(accum).max(BigDecimal.ZERO);
            FixedAssetView v = new FixedAssetView();
            v.setId(a.getId());
            v.setLegalEntityId(a.getLegalEntityId());
            v.setAssetCode(a.getAssetCode());
            v.setName(a.getName());
            v.setAssetKind(a.getAssetKind());
            v.setAssetCategory(a.getAssetCategory());
            v.setAcquisitionDate(a.getAcquisitionDate());
            v.setInServiceDate(a.getInServiceDate());
            v.setAcquisitionCost(a.getAcquisitionCost());
            v.setAccumulatedDepreciation(accum);
            v.setCurrentBookValue("RETIRED".equals(a.getStatus()) || "SOLD".equals(a.getStatus()) ? BigDecimal.ZERO : bookVal);
            v.setAccountId(a.getAccountId());
            GlAccount aa = acctMap.get(a.getAccountId());
            if (aa != null) { v.setAccountCode(aa.getCode()); v.setAccountName(aa.getName()); }
            v.setAccumDeprAccountId(a.getAccumDeprAccountId());
            GlAccount ac = a.getAccumDeprAccountId() == null ? null : acctMap.get(a.getAccumDeprAccountId());
            if (ac != null) v.setAccumDeprAccountName(ac.getName());
            v.setExpenseAccountId(a.getExpenseAccountId());
            GlAccount ex = acctMap.get(a.getExpenseAccountId());
            if (ex != null) v.setExpenseAccountName(ex.getName());
            v.setDepreciationTreatment(a.getDepreciationTreatment());
            v.setDepreciationMethod(a.getDepreciationMethod());
            v.setUsefulLifeYears(a.getUsefulLifeYears());
            v.setDeferredAmortYears(a.getDeferredAmortYears());
            v.setResidualValue(a.getResidualValue());
            v.setPostingMode(a.getPostingMode());
            v.setLocation(a.getLocation());
            v.setMAssetId(a.getMAssetId());
            if (a.getMAssetId() != null) v.setMAssetTag(mTagMap.get(a.getMAssetId()));
            v.setAcquisitionEntryId(a.getAcquisitionEntryId());
            v.setStatus(a.getStatus());
            v.setDisposalDate(a.getDisposalDate());
            v.setDisposalType(a.getDisposalType());
            v.setSalePriceExclTax(a.getSalePriceExclTax());
            v.setSaleTaxCode(a.getSaleTaxCode());
            v.setSaleTaxAmount(a.getSaleTaxAmount());
            v.setDisposalDraftId(a.getDisposalDraftId());
            v.setDisposalEntryId(a.getDisposalEntryId());
            v.setDisposalNote(a.getDisposalNote());
            v.setNote(a.getNote());
            v.setEltDepreciableType(a.getEltDepreciableType());
            v.setEltSubmissionGroupCode(a.getEltSubmissionGroupCode());
            v.setEltSubmissionOfficeCode(a.getEltSubmissionOfficeCode());
            v.setEltSubmissionName(a.getEltSubmissionName());
            v.setEltReportFlag(a.getEltReportFlag());
            v.setEltReportReason(a.getEltReportReason());
            v.setEltQuantity(a.getEltQuantity() == null ? 1 : a.getEltQuantity());
            v.setEltOwnerCode(a.getEltOwnerCode());
            v.setHasPostedDepreciation(hasPostedSet.contains(a.getId()));
            v.setVersion(a.getVersion());
            return v;
        }).toList();
    }

    private DeferralView toDeferralView(String tenantId, GlDeferralSchedule s, Map<Long, GlAccount> acctMap) {
        List<GlDeferralScheduleLine> lines = deferralLineMapper.selectList(new LambdaQueryWrapper<GlDeferralScheduleLine>()
                .eq(GlDeferralScheduleLine::getTenantId, tenantId)
                .eq(GlDeferralScheduleLine::getScheduleId, s.getId())
                .orderByAsc(GlDeferralScheduleLine::getWorkMonth));
        BigDecimal posted = lines.stream()
                .filter(l -> "POSTED".equals(l.getStatus()))
                .map(l -> nz(l.getAmount()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        DeferralView v = new DeferralView();
        v.setId(s.getId());
        v.setLegalEntityId(s.getLegalEntityId());
        v.setName(s.getName());
        v.setSourceEntryId(s.getSourceEntryId());
        v.setPrepaidAccountId(s.getPrepaidAccountId());
        GlAccount pa = acctMap.get(s.getPrepaidAccountId());
        if (pa != null) v.setPrepaidAccountName(pa.getName());
        v.setExpenseAccountId(s.getExpenseAccountId());
        GlAccount ea = acctMap.get(s.getExpenseAccountId());
        if (ea != null) v.setExpenseAccountName(ea.getName());
        v.setTotalAmount(s.getTotalAmount());
        v.setRemainingBalance(Integer.valueOf(1).equals(s.getShortTermExpenseFlag())
                ? BigDecimal.ZERO : s.getTotalAmount().subtract(posted).max(BigDecimal.ZERO));
        v.setStartMonth(s.getStartMonth());
        v.setEndMonth(s.getEndMonth());
        v.setPaymentDate(s.getPaymentDate());
        v.setShortTermExpenseFlag(s.getShortTermExpenseFlag());
        v.setContractGroupKey(s.getContractGroupKey());
        v.setConsistencyWarningNote(s.getConsistencyWarningNote());
        v.setStatus(s.getStatus());
        v.setNote(s.getNote());
        v.setVersion(s.getVersion());
        Map<Long, Integer> entryNumbers = entryNumbers(tenantId, s.getLegalEntityId(),
                lines.stream().map(GlDeferralScheduleLine::getEntryId).toList());
        v.setLines(lines.stream().map(l -> {
            DeferralLineView lv = new DeferralLineView();
            lv.setId(l.getId());
            lv.setWorkMonth(l.getWorkMonth());
            lv.setAmount(l.getAmount());
            lv.setRemainingAfter(l.getRemainingAfter());
            lv.setDraftId(l.getDraftId());
            lv.setEntryId(l.getEntryId());
            lv.setEntryNumber(entryNumbers.get(l.getEntryId()));
            lv.setStatus(l.getStatus());
            return lv;
        }).toList());
        return v;
    }

    /** 表示用仕訳番号を tenant・法人 scope 内でまとめて引く（内部IDは画面に出さない）。 */
    private Map<Long, Integer> entryNumbers(String tenantId, Long legalEntityId, List<Long> entryIds) {
        List<Long> ids = entryIds.stream().filter(Objects::nonNull).distinct().toList();
        if (ids.isEmpty()) {
            // entryId が null の行でも get できるよう HashMap を返す（Map.of は null キーで NPE）
            return new HashMap<>();
        }
        LambdaQueryWrapper<GlEntry> q = new LambdaQueryWrapper<GlEntry>()
                .select(GlEntry::getId, GlEntry::getEntryNumber)
                .eq(GlEntry::getTenantId, tenantId)
                .in(GlEntry::getId, ids);
        if (legalEntityId != null) {
            q.eq(GlEntry::getLegalEntityId, legalEntityId);
        }
        return entryMapper.selectList(q).stream()
                .filter(e -> e.getEntryNumber() != null)
                .collect(Collectors.toMap(GlEntry::getId, GlEntry::getEntryNumber));
    }

    private DepreciationHistoryView toHistoryView(GlFixedAssetDepreciation r, GlFixedAsset a, GlPeriod p,
                                                  Integer entryNumber) {
        DepreciationHistoryView v = new DepreciationHistoryView();
        v.setId(r.getId());
        v.setFixedAssetId(r.getFixedAssetId());
        if (a != null) { v.setAssetCode(a.getAssetCode()); v.setAssetName(a.getName()); }
        v.setPeriodId(r.getPeriodId());
        if (p != null) v.setPeriodName(p.getName());
        v.setRunScope(r.getRunScope());
        v.setTargetMonthKey(r.getTargetMonthKey());
        v.setOpeningBookValue(r.getOpeningBookValue());
        v.setDepreciationLimit(r.getDepreciationLimit());
        v.setDepreciationAmount(r.getDepreciationAmount());
        v.setClosingBookValue(r.getClosingBookValue());
        v.setRevisedAcquisitionCost(r.getRevisedAcquisitionCost());
        v.setRevisedRateApplied(r.getRevisedRateApplied());
        v.setPeriodMonths(r.getPeriodMonths());
        v.setUsedMonths(r.getUsedMonths());
        v.setAppliedRate(r.getAppliedRate());
        v.setDraftId(r.getDraftId());
        v.setEntryId(r.getEntryId());
        v.setEntryNumber(entryNumber);
        v.setStatus(r.getStatus());
        v.setCreatedAt(r.getCreatedAt());
        return v;
    }

    private static LineRequest line(String side, Long accountId, BigDecimal amount,
                                    String subType, Long subId, String subName,
                                    String taxCode, String desc) {
        LineRequest lr = new LineRequest();
        lr.setSide(side);
        lr.setAccountId(accountId);
        lr.setAmount(amount);
        lr.setSubledgerType(subType);
        lr.setSubledgerId(subId);
        lr.setSubledgerName(subName);
        lr.setTaxCode(taxCode);
        lr.setDescription(desc);
        return lr;
    }

    private static Beppyo16Row newGroup(String key, String label) {
        Beppyo16Row r = new Beppyo16Row();
        r.setGroupKey(key);
        r.setGroupLabel(label);
        r.setAcquisitionCostTotal(BigDecimal.ZERO);
        r.setOpeningBookValueTotal(BigDecimal.ZERO);
        r.setDepreciationLimitTotal(BigDecimal.ZERO);
        r.setDepreciationAmountTotal(BigDecimal.ZERO);
        r.setClosingBookValueTotal(BigDecimal.ZERO);
        return r;
    }

    private static String normalizeRunScope(String scope) {
        return "MONTHLY".equalsIgnoreCase(scope) ? "MONTHLY" : "YEAR_END";
    }

    private static String resolveTargetMonthKey(String runScope, String targetMonth, GlPeriod period) {
        if ("MONTHLY".equals(runScope)) {
            if (targetMonth == null || targetMonth.isBlank()) {
                return YearMonth.from(period.getEndDate()).toString();
            }
            return YearMonth.parse(targetMonth.trim()).toString();
        }
        return "YEAR_END";
    }

    private static void addCell(PdfPTable table, Font font, String text, int align) {
        PdfPCell c = new PdfPCell(new Phrase(text == null ? "" : text, font));
        c.setHorizontalAlignment(align);
        c.setPadding(2.5f);
        table.addCell(c);
    }

    private static String yen(BigDecimal v) {
        return String.format("%,d", nz(v).longValue());
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    private static String blankToNull(String s) {
        return (s == null || s.isBlank()) ? null : s.trim();
    }
}
