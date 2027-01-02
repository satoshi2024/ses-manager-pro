package com.ses.service.gl.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.FiscalYears;
import com.ses.dto.gl.GlFoundationDtos.AccountSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.AccountView;
import com.ses.dto.gl.GlFoundationDtos.MasterHistoryView;
import com.ses.dto.gl.GlFoundationDtos.PeriodSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.SettingSaveRequest;
import com.ses.dto.gl.GlFoundationDtos.TaxCodePeriodItem;
import com.ses.dto.gl.GlFoundationDtos.TaxCodeScheduleView;
import com.ses.dto.gl.GlFoundationDtos.TaxPreviewResponse;
import com.ses.entity.gl.GlAccount;
import com.ses.entity.gl.GlMasterHistory;
import com.ses.entity.gl.GlPeriod;
import com.ses.entity.gl.GlSetting;
import com.ses.entity.gl.GlTaxCode;
import com.ses.mapper.gl.GlAccountMapper;
import com.ses.mapper.gl.GlEntryMapper;
import com.ses.mapper.gl.GlMasterHistoryMapper;
import com.ses.mapper.gl.GlPeriodMapper;
import com.ses.mapper.gl.GlPeriodMonthMapper;
import com.ses.mapper.gl.GlSettingMapper;
import com.ses.mapper.gl.GlTaxCodeMapper;
import com.ses.service.SystemConfigService;
import com.ses.service.gl.GlDefaultAccounts;
import com.ses.service.gl.GlFoundationService;
import com.ses.service.gl.GlMasterHistoryService;
import com.ses.service.gl.GlScopeService;
import com.ses.service.gl.etax.GlEtaxDefaults;
import com.ses.service.gl.GlTaxCalculator;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 会計帳簿土台（AC-02 #1566）の実装。 */
@Service
@RequiredArgsConstructor
public class GlFoundationServiceImpl implements GlFoundationService {

    private static final Set<String> TAX_ACCOUNTING_METHODS = Set.of("EXCLUSIVE", "INCLUSIVE");
    private static final Set<String> TAX_PAYER_TYPES = Set.of("TAXABLE", "EXEMPT");
    private static final Set<String> DEPRECIATION_FREQUENCIES = Set.of("YEAR_END", "MONTHLY");
    private static final Set<String> OUTSOURCING_SECTIONS = Set.of("COST_OF_SALES", "SGA");
    private static final Set<String> ROUNDING_MODES = Set.of("DOWN", "HALF_UP", "UP");
    private static final Set<String> CATEGORIES = Set.of("ASSET", "LIABILITY", "EQUITY", "REVENUE", "EXPENSE");
    private static final Set<String> NORMAL_BALANCES = Set.of("DEBIT", "CREDIT");
    private static final Set<String> SUBLEDGER_TYPES = Set.of("NONE", "PARTNER", "BANK_ACCOUNT", "EMPLOYEE", "FIXED_ASSET");
    /** 科目区分ごとに選べる表示区分。画面（gl-settings.js）の選択肢と同じ内容にする。 */
    private static final Map<String, Set<String>> SECTIONS_BY_CATEGORY = Map.of(
            "ASSET", Set.of("CURRENT_ASSET", "FIXED_ASSET", "DEFERRED_ASSET"),
            "LIABILITY", Set.of("CURRENT_LIABILITY", "FIXED_LIABILITY"),
            "EQUITY", Set.of("EQUITY"),
            "REVENUE", Set.of("REVENUE", "NON_OPERATING_INCOME", "EXTRAORDINARY_INCOME"),
            "EXPENSE", Set.of("COST_OF_SALES", "SGA", "NON_OPERATING_EXPENSE", "EXTRAORDINARY_EXPENSE",
                    "INCOME_TAX"));
    private static final Set<String> DISPLAY_SECTIONS = Set.of(
            "CURRENT_ASSET", "FIXED_ASSET", "DEFERRED_ASSET",
            "CURRENT_LIABILITY", "FIXED_LIABILITY", "EQUITY",
            "REVENUE", "COST_OF_SALES", "SGA",
            "NON_OPERATING_INCOME", "NON_OPERATING_EXPENSE",
            "EXTRAORDINARY_INCOME", "EXTRAORDINARY_EXPENSE", "INCOME_TAX"
    );

    private final GlScopeService scopeService;
    private final GlSettingMapper settingMapper;
    private final GlPeriodMapper periodMapper;
    private final GlAccountMapper accountMapper;
    private final GlEntryMapper entryMapper;
    private final GlPeriodMonthMapper periodMonthMapper;
    private final GlTaxCodeMapper taxCodeMapper;
    private final GlMasterHistoryMapper historyMapper;
    private final GlMasterHistoryService historyService;
    private final SystemConfigService systemConfigService;
    private final Clock clock;

    @Override
    public List<GlScopeService.LegalEntityOption> listLegalEntities() {
        return scopeService.allowedLegalEntities();
    }

    @Override
    public GlSetting getCurrentSetting(Long legalEntityId, LocalDate asOf) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        LocalDate date = asOf == null ? LocalDate.now(clock) : asOf;
        GlSetting effective = settingMapper.selectEffective(tenantId, entityId, date);
        return effective != null ? effective : settingMapper.selectLatest(tenantId, entityId);
    }

    @Override
    public List<GlSetting> listSettings(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        return settingMapper.selectList(new LambdaQueryWrapper<GlSetting>()
                .eq(GlSetting::getTenantId, tenantId)
                .eq(GlSetting::getLegalEntityId, entityId)
                .orderByDesc(GlSetting::getEffectiveFrom));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlSetting saveSetting(SettingSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        validateSetting(request);

        GlSetting existing = settingMapper.selectOne(new LambdaQueryWrapper<GlSetting>()
                .eq(GlSetting::getTenantId, tenantId)
                .eq(GlSetting::getLegalEntityId, entityId)
                .eq(GlSetting::getEffectiveFrom, request.getEffectiveFrom()));

        if (existing != null && request.getId() != null && !Objects.equals(existing.getId(), request.getId())) {
            // 開いた設定とは別の設定がその適用開始日に既にある。version が偶然一致しても
            // 別設定を上書きせず、他利用者の更新とも言わずに事実を返す。
            throw BusinessException.of(409, "error.gl.setting.duplicateEffectiveFrom",
                    request.getEffectiveFrom().toString());
        }
        if (existing == null) {
            GlSetting created = new GlSetting();
            created.setTenantId(tenantId);
            created.setLegalEntityId(entityId);
            applySettingFields(created, request, true);
            created.setCreatedBy(scopeService.currentUserId());
            created.setUpdatedBy(scopeService.currentUserId());
            try {
                settingMapper.insert(created);
            } catch (DuplicateKeyException dup) {
                // 同じ適用開始日の設定が同時に登録された場合も、競合でなく重複として案内する。
                throw BusinessException.of(409, "error.gl.setting.duplicateEffectiveFrom",
                        request.getEffectiveFrom().toString());
            }
            syncOutsourcingDisplaySection(tenantId, entityId, created, request.getReason());
            historyService.record(tenantId, entityId, "SETTING", created.getId(), "CREATE",
                    null, created, scopeService.currentUserId(), scopeService.currentUserName(), request.getReason());
            return created;
        }
        // ここへ来るのは対象が開いた設定そのもの（id一致）か、id未送信の従来経路だけ。
        // version不一致はその設定自体の更新競合として扱う。
        if (request.getVersion() != null && !Objects.equals(existing.getVersion(), request.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        GlSetting before = copySetting(existing);
        applySettingFields(existing, request, false);
        existing.setUpdatedBy(scopeService.currentUserId());
        int updated = settingMapper.update(null, new UpdateWrapper<GlSetting>()
                .eq("id", existing.getId())
                .eq("tenant_id", tenantId)
                .eq("version", existing.getVersion())
                .set("effective_from", existing.getEffectiveFrom())
                .set("bookkeeping_start_date", existing.getBookkeepingStartDate())
                .set("auto_posting_start_date", existing.getAutoPostingStartDate())
                .set("tax_accounting_method", existing.getTaxAccountingMethod())
                .set("tax_payer_type", existing.getTaxPayerType())
                .set("tax_calculation_method", existing.getTaxCalculationMethod())
                .set("small_amount_exception_enabled", existing.getSmallAmountExceptionEnabled())
                .set("depreciation_posting_frequency", existing.getDepreciationPostingFrequency())
                .set("outsourcing_display_section", existing.getOutsourcingDisplaySection())
                .set("tax_rounding_mode", existing.getTaxRoundingMode())
                .set("normal_business_cycle_months", existing.getNormalBusinessCycleMonths())
                .set("normal_business_cycle_days", existing.getNormalBusinessCycleDays())
                .set("updated_by", existing.getUpdatedBy())
                .setSql("version = version + 1"));
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        existing.setVersion(existing.getVersion() + 1);
        syncOutsourcingDisplaySection(tenantId, entityId, existing, request.getReason());
        historyService.record(tenantId, entityId, "SETTING", existing.getId(), "UPDATE",
                before, existing, scopeService.currentUserId(), scopeService.currentUserName(), request.getReason());
        return existing;
    }

    private void validateSetting(SettingSaveRequest req) {
        if (!TAX_ACCOUNTING_METHODS.contains(req.getTaxAccountingMethod())) {
            throw BusinessException.of(400, "error.gl.setting.invalidTaxMethod");
        }
        if (!TAX_PAYER_TYPES.contains(req.getTaxPayerType())) {
            throw BusinessException.of(400, "error.gl.setting.invalidTaxPayer");
        }
        if ("EXEMPT".equals(req.getTaxPayerType()) && "EXCLUSIVE".equals(req.getTaxAccountingMethod())) {
            throw BusinessException.of(400, "error.gl.setting.exemptMustBeInclusive");
        }
        String calc = req.getTaxCalculationMethod() == null || req.getTaxCalculationMethod().isBlank()
                ? "GENERAL" : req.getTaxCalculationMethod();
        if (!"GENERAL".equals(calc)) {
            throw BusinessException.of(400, "error.gl.setting.onlyGeneralTaxAllowed");
        }
        String freq = req.getDepreciationPostingFrequency() == null || req.getDepreciationPostingFrequency().isBlank()
                ? "YEAR_END" : req.getDepreciationPostingFrequency();
        if (!DEPRECIATION_FREQUENCIES.contains(freq)) {
            throw BusinessException.of(400, "error.gl.setting.invalidDepreciationFrequency");
        }
        String outSec = req.getOutsourcingDisplaySection() == null || req.getOutsourcingDisplaySection().isBlank()
                ? "COST_OF_SALES" : req.getOutsourcingDisplaySection();
        if (!OUTSOURCING_SECTIONS.contains(outSec)) {
            throw BusinessException.of(400, "error.gl.setting.invalidOutsourcingSection");
        }
        if (!ROUNDING_MODES.contains(req.getTaxRoundingMode())) {
            throw BusinessException.of(400, "error.gl.setting.invalidRoundingMode");
        }
        int months = req.getNormalBusinessCycleMonths() == null ? 2 : req.getNormalBusinessCycleMonths();
        if (months < 1 || months > 2) {
            throw BusinessException.of(400, "error.gl.setting.cycleMonthsExceeded");
        }
        if (req.getNormalBusinessCycleDays() != null
                && (req.getNormalBusinessCycleDays() < 1 || req.getNormalBusinessCycleDays() > 60)) {
            throw BusinessException.of(400, "error.gl.setting.cycleDaysExceeded");
        }
    }

    /**
     * 設定項目を反映する。未送信（null/空）の任意項目は、更新時は既存値を保持し
     * 新規時だけ既定値を入れる（編集で既定値へ戻さない。#1675）。
     * autoPostingStartDate / normalBusinessCycleDays は画面で空にして消せる項目のため null をクリアとして扱う。
     */
    private void applySettingFields(GlSetting target, SettingSaveRequest req, boolean create) {
        target.setEffectiveFrom(req.getEffectiveFrom());
        target.setBookkeepingStartDate(req.getBookkeepingStartDate());
        target.setAutoPostingStartDate(req.getAutoPostingStartDate());
        target.setTaxAccountingMethod(req.getTaxAccountingMethod());
        target.setTaxPayerType(req.getTaxPayerType());
        target.setTaxCalculationMethod("GENERAL");
        if (req.getSmallAmountExceptionEnabled() != null) {
            target.setSmallAmountExceptionEnabled(req.getSmallAmountExceptionEnabled());
        } else if (create) {
            target.setSmallAmountExceptionEnabled(1);
        }
        if (req.getDepreciationPostingFrequency() != null && !req.getDepreciationPostingFrequency().isBlank()) {
            target.setDepreciationPostingFrequency(req.getDepreciationPostingFrequency());
        } else if (create) {
            target.setDepreciationPostingFrequency("YEAR_END");
        }
        if (req.getOutsourcingDisplaySection() != null && !req.getOutsourcingDisplaySection().isBlank()) {
            target.setOutsourcingDisplaySection(req.getOutsourcingDisplaySection());
        } else if (create) {
            target.setOutsourcingDisplaySection("COST_OF_SALES");
        }
        target.setTaxRoundingMode(req.getTaxRoundingMode());
        if (req.getNormalBusinessCycleMonths() != null) {
            target.setNormalBusinessCycleMonths(req.getNormalBusinessCycleMonths());
        } else if (create) {
            target.setNormalBusinessCycleMonths(2);
        }
        target.setNormalBusinessCycleDays(req.getNormalBusinessCycleDays());
    }

    /**
     * 外注費（5110）の表示区分を会計設定に合わせて同期する（#1576）。
     * 科目マスタは現在の表示区分を持つため、保存した設定が今日時点で有効な設定
     * （適用開始日が今日以前で最新のもの）のときだけ同期する。過去の設定（より新しい
     * 設定に置き換わったもの）や未来の設定を保存しても現在の表示区分は変えない。
     */
    private void syncOutsourcingDisplaySection(String tenantId, Long entityId, GlSetting saved, String reason) {
        String section = saved.getOutsourcingDisplaySection();
        if (section == null || section.isBlank()) return;
        GlSetting effectiveToday = settingMapper.selectEffective(tenantId, entityId, LocalDate.now(clock));
        if (effectiveToday == null || !Objects.equals(effectiveToday.getId(), saved.getId())) {
            return;
        }
        GlAccount outsourcing = accountMapper.selectOne(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .eq(GlAccount::getCode, GlDefaultAccounts.CODE_OUTSOURCING));
        if (outsourcing == null || Objects.equals(outsourcing.getDisplaySection(), section)) {
            return;
        }
        GlAccount before = copyAccount(outsourcing);
        outsourcing.setDisplaySection(section);
        outsourcing.setUpdatedBy(scopeService.currentUserId());
        accountMapper.updateById(outsourcing);
        historyService.record(tenantId, entityId, "ACCOUNT", outsourcing.getId(), "UPDATE",
                before, outsourcing, scopeService.currentUserId(), scopeService.currentUserName(),
                reason != null && !reason.isBlank() ? reason : "外注費表示区分の同期");
    }

    @Override
    public List<GlPeriod> listPeriods(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        return periodMapper.selectList(new LambdaQueryWrapper<GlPeriod>()
                .eq(GlPeriod::getTenantId, tenantId)
                .eq(GlPeriod::getLegalEntityId, entityId)
                .orderByAsc(GlPeriod::getPeriodNumber));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlPeriod createPeriod(PeriodSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        if (request.getEndDate().isBefore(request.getStartDate())) {
            throw BusinessException.of(400, "error.gl.period.invalidDateRange");
        }
        List<GlPeriod> existing = periodMapper.selectAllForUpdate(tenantId, entityId);
        for (GlPeriod p : existing) {
            if (Objects.equals(p.getPeriodNumber(), request.getPeriodNumber())) {
                throw BusinessException.of(409, "error.gl.period.duplicateNumber");
            }
        }
        GlPeriod candidate = new GlPeriod();
        candidate.setPeriodNumber(request.getPeriodNumber());
        candidate.setStartDate(request.getStartDate());
        candidate.setEndDate(request.getEndDate());
        List<GlPeriod> merged = new ArrayList<>(existing);
        merged.add(candidate);
        validateContiguousPeriods(merged);

        candidate.setTenantId(tenantId);
        candidate.setLegalEntityId(entityId);
        candidate.setName(request.getName().trim());
        candidate.setStatus("OPEN");
        candidate.setCreatedBy(scopeService.currentUserId());
        candidate.setUpdatedBy(scopeService.currentUserId());
        try {
            periodMapper.insert(candidate);
        } catch (DuplicateKeyException dup) {
            throw BusinessException.of(409, "error.gl.period.duplicateNumber");
        }
        historyService.record(tenantId, entityId, "PERIOD", candidate.getId(), "CREATE",
                null, candidate, scopeService.currentUserId(), scopeService.currentUserName(), request.getReason());
        return candidate;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public GlPeriod updatePeriod(Long periodId, PeriodSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        GlPeriod target = periodMapper.selectByIdForUpdate(periodId, tenantId);
        if (target == null) {
            throw BusinessException.of(404, "error.gl.period.notFound");
        }
        Long entityId = scopeService.requireLegalEntityAccess(target.getLegalEntityId());
        if (request.getVersion() != null && !Objects.equals(target.getVersion(), request.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        if ("FINALIZED".equals(target.getStatus())) {
            throw BusinessException.of(409, "error.gl.period.finalized");
        }
        if (request.getEndDate().isBefore(request.getStartDate())) {
            throw BusinessException.of(400, "error.gl.period.invalidDateRange");
        }
        boolean boundaryChanged = !Objects.equals(target.getStartDate(), request.getStartDate())
                || !Objects.equals(target.getEndDate(), request.getEndDate())
                || !Objects.equals(target.getPeriodNumber(), request.getPeriodNumber());
        if (boundaryChanged && (entryMapper.countByPeriod(tenantId, periodId) > 0
                || periodMonthMapper.countNonOpenByPeriod(tenantId, periodId) > 0)) {
            throw BusinessException.of(409, "error.gl.period.hasEntriesOrClosedMonths");
        }
        List<GlPeriod> existing = periodMapper.selectAllForUpdate(tenantId, entityId);
        GlPeriod before = copyPeriod(target);
        List<GlPeriod> merged = new ArrayList<>();
        for (GlPeriod p : existing) {
            if (Objects.equals(p.getId(), periodId)) {
                GlPeriod edited = copyPeriod(p);
                edited.setPeriodNumber(request.getPeriodNumber());
                edited.setStartDate(request.getStartDate());
                edited.setEndDate(request.getEndDate());
                merged.add(edited);
            } else {
                if (Objects.equals(p.getPeriodNumber(), request.getPeriodNumber())) {
                    throw BusinessException.of(409, "error.gl.period.duplicateNumber");
                }
                merged.add(p);
            }
        }
        validateContiguousPeriods(merged);

        target.setPeriodNumber(request.getPeriodNumber());
        target.setName(request.getName().trim());
        target.setStartDate(request.getStartDate());
        target.setEndDate(request.getEndDate());
        target.setUpdatedBy(scopeService.currentUserId());
        int updated;
        try {
            updated = periodMapper.updateById(target);
        } catch (DuplicateKeyException dup) {
            throw BusinessException.of(409, "error.gl.period.duplicateNumber");
        }
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        historyService.record(tenantId, entityId, "PERIOD", target.getId(), "UPDATE",
                before, target, scopeService.currentUserId(), scopeService.currentUserName(), request.getReason());
        return target;
    }

    /** 期間集合に重複や空きが無いことを検証する（短い第1期は許容）。 */
    private void validateContiguousPeriods(List<GlPeriod> periods) {
        List<GlPeriod> sorted = periods.stream()
                .sorted(Comparator.comparing(GlPeriod::getStartDate).thenComparing(GlPeriod::getPeriodNumber))
                .toList();
        for (int i = 1; i < sorted.size(); i++) {
            GlPeriod prev = sorted.get(i - 1);
            GlPeriod curr = sorted.get(i);
            LocalDate expectedNext = prev.getEndDate().plusDays(1);
            if (!curr.getStartDate().isAfter(prev.getEndDate())) {
                throw BusinessException.of(400, "error.gl.period.overlap");
            }
            if (!curr.getStartDate().equals(expectedNext)) {
                throw BusinessException.of(400, "error.gl.period.gap");
            }
        }
    }

    @Override
    public List<AccountView> listAccounts(Long legalEntityId, boolean includeDisabled) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        LambdaQueryWrapper<GlAccount> q = new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .orderByAsc(GlAccount::getSortOrder)
                .orderByAsc(GlAccount::getCode);
        if (!includeDisabled) {
            q.eq(GlAccount::getEnabled, 1);
        }
        List<GlAccount> accounts = accountMapper.selectList(q);
        Map<Long, Long> postedCounts = new LinkedHashMap<>();
        for (Map<String, Object> row : accountMapper.countPostedLinesByAccount(tenantId, entityId)) {
            Object idObj = row.containsKey("accountId") ? row.get("accountId") : row.get("ACCOUNTID");
            Object cntObj = row.containsKey("cnt") ? row.get("cnt") : row.get("CNT");
            if (idObj instanceof Number idN && cntObj instanceof Number cntN) {
                postedCounts.put(idN.longValue(), cntN.longValue());
            }
        }
        return accounts.stream()
                .map(a -> toAccountView(a, postedCounts.getOrDefault(a.getId(), 0L) > 0))
                .toList();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int initializeDefaultAccounts(Long legalEntityId) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        List<GlAccount> existing = accountMapper.selectList(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId));
        Set<String> existingCodes = existing.stream().map(GlAccount::getCode).collect(Collectors.toSet());
        // 外注費（5110）を新規投入するときは、既定値でなく今日時点で有効な設定の表示区分に合わせる。
        String outsourcingSection = null;
        if (!existingCodes.contains(GlDefaultAccounts.CODE_OUTSOURCING)) {
            GlSetting effectiveToday = settingMapper.selectEffective(tenantId, entityId, LocalDate.now(clock));
            if (effectiveToday != null && effectiveToday.getOutsourcingDisplaySection() != null
                    && !effectiveToday.getOutsourcingDisplaySection().isBlank()) {
                outsourcingSection = effectiveToday.getOutsourcingDisplaySection();
            }
        }
        int inserted = 0;
        for (GlDefaultAccounts.AccountDef def : GlDefaultAccounts.DEFAULTS) {
            if (existingCodes.contains(def.code())) {
                continue;
            }
            GlAccount account = new GlAccount();
            account.setTenantId(tenantId);
            account.setLegalEntityId(entityId);
            account.setCode(def.code());
            account.setName(def.name());
            account.setNameKana(def.nameKana());
            account.setCategory(def.category());
            account.setDisplaySection(GlDefaultAccounts.CODE_OUTSOURCING.equals(def.code())
                    && outsourcingSection != null ? outsourcingSection : def.displaySection());
            account.setNormalBalance(def.normalBalance());
            account.setSubledgerType(def.subledgerType());
            account.setDefaultTaxCode(def.defaultTaxCode());
            account.setEtaxAccountCode(GlEtaxDefaults.ACCOUNT_CODES.get(def.code()));
            account.setDetailStatementType(GlEtaxDefaults.DETAIL_TYPES.get(def.code()));
            account.setValidFrom(LocalDate.of(2000, 1, 1));
            account.setSortOrder(def.sortOrder());
            account.setEnabled(1);
            account.setCreatedBy(scopeService.currentUserId());
            account.setUpdatedBy(scopeService.currentUserId());
            accountMapper.insert(account);
            historyService.record(tenantId, entityId, "ACCOUNT", account.getId(), "INIT",
                    null, account, scopeService.currentUserId(), scopeService.currentUserName(), "初期勘定科目投入");
            inserted++;
        }
        return inserted;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AccountView createAccount(AccountSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(request.getLegalEntityId());
        validateAccount(request, null);
        Long dup = accountMapper.selectCount(new LambdaQueryWrapper<GlAccount>()
                .eq(GlAccount::getTenantId, tenantId)
                .eq(GlAccount::getLegalEntityId, entityId)
                .eq(GlAccount::getCode, request.getCode().trim()));
        if (dup != null && dup > 0) {
            throw BusinessException.of(409, "error.gl.account.duplicateCode");
        }
        GlAccount account = new GlAccount();
        account.setTenantId(tenantId);
        account.setLegalEntityId(entityId);
        applyAccountFields(account, request, true);
        account.setCreatedBy(scopeService.currentUserId());
        account.setUpdatedBy(scopeService.currentUserId());
        try {
            accountMapper.insert(account);
        } catch (DuplicateKeyException dupKey) {
            throw BusinessException.of(409, "error.gl.account.duplicateCode");
        }
        historyService.record(tenantId, entityId, "ACCOUNT", account.getId(), "CREATE",
                null, account, scopeService.currentUserId(), scopeService.currentUserName(), request.getReason());
        return toAccountView(tenantId, account);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public AccountView updateAccount(Long accountId, AccountSaveRequest request) {
        String tenantId = scopeService.requireTenantId();
        GlAccount target = accountMapper.selectById(accountId);
        if (target == null) {
            throw BusinessException.of(404, "error.gl.account.notFound");
        }
        scopeService.assertEntityAccess(target.getTenantId(), target.getLegalEntityId());
        if (request.getVersion() != null && !Objects.equals(target.getVersion(), request.getVersion())) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        validateAccount(request, target);

        long postedCount = accountMapper.countPostedLines(tenantId, accountId);
        if (postedCount > 0) {
            if (!Objects.equals(target.getCategory(), request.getCategory())
                    || !Objects.equals(target.getNormalBalance(), request.getNormalBalance())
                    || !Objects.equals(target.getCode(), request.getCode().trim())) {
                throw BusinessException.of(409, "error.gl.account.usedCannotChangeCategory");
            }
        } else if (!Objects.equals(target.getCode(), request.getCode().trim())) {
            Long dup = accountMapper.selectCount(new LambdaQueryWrapper<GlAccount>()
                    .eq(GlAccount::getTenantId, tenantId)
                    .eq(GlAccount::getLegalEntityId, target.getLegalEntityId())
                    .eq(GlAccount::getCode, request.getCode().trim())
                    .ne(GlAccount::getId, accountId));
            if (dup != null && dup > 0) {
                throw BusinessException.of(409, "error.gl.account.duplicateCode");
            }
        }

        GlAccount before = copyAccount(target);
        applyAccountFields(target, request, false);
        target.setUpdatedBy(scopeService.currentUserId());
        int updated;
        try {
            updated = accountMapper.updateById(target);
        } catch (DuplicateKeyException dupKey) {
            throw BusinessException.of(409, "error.gl.account.duplicateCode");
        }
        if (updated != 1) {
            throw BusinessException.of(409, "error.common.optimisticLock");
        }
        historyService.record(tenantId, target.getLegalEntityId(), "ACCOUNT", target.getId(), "UPDATE",
                before, target, scopeService.currentUserId(), scopeService.currentUserName(), request.getReason());
        return toAccountView(tenantId, target);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public void deleteAccount(Long accountId, String reason) {
        String tenantId = scopeService.requireTenantId();
        GlAccount target = accountMapper.selectById(accountId);
        if (target == null) {
            throw BusinessException.of(404, "error.gl.account.notFound");
        }
        scopeService.assertEntityAccess(target.getTenantId(), target.getLegalEntityId());
        if (accountMapper.countPostedLines(tenantId, accountId) > 0) {
            throw BusinessException.of(409, "error.gl.account.usedCannotDelete");
        }
        if (accountMapper.countDraftLines(tenantId, accountId) > 0) {
            throw BusinessException.of(409, "error.gl.account.usedInDraftCannotDelete");
        }
        historyService.record(tenantId, target.getLegalEntityId(), "ACCOUNT", target.getId(), "DISABLE",
                target, Map.of("deleted", true, "code", target.getCode()),
                scopeService.currentUserId(), scopeService.currentUserName(), reason);
        accountMapper.deleteById(accountId);
    }

    private void validateAccount(AccountSaveRequest req, GlAccount existing) {
        if (!CATEGORIES.contains(req.getCategory())) {
            throw BusinessException.of(400, "error.gl.account.invalidCategory");
        }
        if (!DISPLAY_SECTIONS.contains(req.getDisplaySection())) {
            throw BusinessException.of(400, "error.gl.account.invalidDisplaySection");
        }
        // 区分と表示区分が食い違うと、貸借対照表・損益計算書の合計が合わなくなる（#1852）。
        if (!SECTIONS_BY_CATEGORY.get(req.getCategory()).contains(req.getDisplaySection())) {
            throw BusinessException.of(400, "error.gl.account.sectionCategoryMismatch");
        }
        if (!NORMAL_BALANCES.contains(req.getNormalBalance())) {
            throw BusinessException.of(400, "error.gl.account.invalidNormalBalance");
        }
        String subledgerType = req.getSubledgerType() == null || req.getSubledgerType().isBlank()
                ? (existing == null ? "NONE" : existing.getSubledgerType()) : req.getSubledgerType();
        if (!SUBLEDGER_TYPES.contains(subledgerType)) {
            throw BusinessException.of(400, "error.gl.account.invalidSubledgerType");
        }
        LocalDate validFrom = req.getValidFrom() != null ? req.getValidFrom()
                : existing != null && existing.getValidFrom() != null ? existing.getValidFrom()
                : LocalDate.of(2000, 1, 1);
        if (req.getValidTo() != null && req.getValidTo().isBefore(validFrom)) {
            throw BusinessException.of(400, "error.gl.period.invalidDateRange");
        }
        if (req.getSortOrder() != null && req.getSortOrder() < 0) {
            throw BusinessException.of(400, "error.gl.validation.sortOrderRange");
        }
        if (req.getEnabled() != null && req.getEnabled() != 0 && req.getEnabled() != 1) {
            throw BusinessException.of(400, "error.gl.validation.enabledRange");
        }
    }

    /**
     * 科目項目を反映する。表示順・有効/無効等は未送信（null）なら既存値を保持し、
     * 明示送信（表示順0・無効0含む）だけを反映する（#1675）。
     * 編集画面には表示順・有効欄があり、修正前の編集で0になった表示順も直せる。
     * 新規時の表示順は初期科目と同じく科目コードの数値を既定とし、先頭へ出ないようにする。
     */
    private void applyAccountFields(GlAccount target, AccountSaveRequest req, boolean create) {
        target.setCode(req.getCode().trim());
        target.setName(req.getName().trim());
        target.setNameKana(blankToNull(req.getNameKana()));
        target.setCategory(req.getCategory());
        target.setDisplaySection(req.getDisplaySection());
        target.setNormalBalance(req.getNormalBalance());
        if (req.getSubledgerType() != null && !req.getSubledgerType().isBlank()) {
            target.setSubledgerType(req.getSubledgerType());
        } else if (create) {
            target.setSubledgerType("NONE");
        }
        target.setDefaultTaxCode(blankToNull(req.getDefaultTaxCode()));
        target.setEtaxAccountCode(blankToNull(req.getEtaxAccountCode()));
        target.setDetailStatementType(blankToNull(req.getDetailStatementType()));
        if (req.getValidFrom() != null) {
            target.setValidFrom(req.getValidFrom());
        } else if (create) {
            target.setValidFrom(LocalDate.of(2000, 1, 1));
        }
        target.setValidTo(req.getValidTo());
        if (req.getSortOrder() != null) {
            target.setSortOrder(req.getSortOrder());
        } else if (create) {
            target.setSortOrder(defaultSortOrder(req.getCode()));
        }
        if (req.getEnabled() != null) {
            target.setEnabled(req.getEnabled());
        } else if (create) {
            target.setEnabled(1);
        }
    }

    /** 初期科目（GlDefaultAccounts）と同じく、数字コードはその数値を表示順の既定にする。 */
    private static int defaultSortOrder(String code) {
        if (code == null) {
            return 0;
        }
        try {
            return Integer.parseInt(code.trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public List<TaxCodeScheduleView> listTaxCodes(LocalDate asOf) {
        String tenantId = scopeService.requireTenantId();
        LocalDate date = asOf == null ? LocalDate.now(clock) : asOf;
        List<GlTaxCode> rows = taxCodeMapper.selectList(new LambdaQueryWrapper<GlTaxCode>()
                .eq(GlTaxCode::getTenantId, tenantId)
                .eq(GlTaxCode::getEnabled, 1)
                .orderByAsc(GlTaxCode::getSortOrder)
                .orderByAsc(GlTaxCode::getCode)
                .orderByAsc(GlTaxCode::getEffectiveFrom));

        Map<String, List<GlTaxCode>> grouped = new LinkedHashMap<>();
        for (GlTaxCode row : rows) {
            grouped.computeIfAbsent(row.getCode(), k -> new ArrayList<>()).add(row);
        }

        List<TaxCodeScheduleView> result = new ArrayList<>();
        for (List<GlTaxCode> scheduleRows : grouped.values()) {
            GlTaxCode active = scheduleRows.stream()
                    .filter(r -> !r.getEffectiveFrom().isAfter(date)
                            && (r.getEffectiveTo() == null || !r.getEffectiveTo().isBefore(date)))
                    .findFirst()
                    .orElse(scheduleRows.get(scheduleRows.size() - 1));
            GlTaxCode next = scheduleRows.stream()
                    .filter(r -> r.getEffectiveFrom().isAfter(date))
                    .findFirst()
                    .orElse(null);

            TaxCodeScheduleView view = new TaxCodeScheduleView();
            view.setId(active.getId());
            view.setCode(active.getCode());
            view.setName(active.getName());
            view.setTaxCategory(active.getTaxCategory());
            view.setTaxRate(active.getTaxRate());
            view.setNationalRate(active.getNationalRate());
            view.setLocalRate(active.getLocalRate());
            view.setDeductibleRatio(active.getDeductibleRatio());
            view.setRequiresInvoiceReg(active.getRequiresInvoiceReg());
            view.setEffectiveFrom(active.getEffectiveFrom());
            view.setEffectiveTo(active.getEffectiveTo());
            view.setActiveToday(!active.getEffectiveFrom().isAfter(date)
                    && (active.getEffectiveTo() == null || !active.getEffectiveTo().isBefore(date)));
            if (next != null) {
                view.setNextChangeDate(next.getEffectiveFrom());
                view.setNextTaxRate(next.getTaxRate());
                view.setNextDeductibleRatio(next.getDeductibleRatio());
            }
            view.setSchedule(scheduleRows.stream().map(r -> {
                TaxCodePeriodItem item = new TaxCodePeriodItem();
                item.setId(r.getId());
                item.setTaxRate(r.getTaxRate());
                item.setNationalRate(r.getNationalRate());
                item.setLocalRate(r.getLocalRate());
                item.setDeductibleRatio(r.getDeductibleRatio());
                item.setEffectiveFrom(r.getEffectiveFrom());
                item.setEffectiveTo(r.getEffectiveTo());
                return item;
            }).toList());
            result.add(view);
        }
        return result;
    }

    @Override
    public GlTaxCode resolveTaxCode(String tenantId, String code, LocalDate txDate) {
        if (code == null || code.isBlank() || txDate == null) {
            return null;
        }
        GlTaxCode resolved = taxCodeMapper.selectEffective(tenantId, code.trim(), txDate);
        if (resolved == null) {
            throw BusinessException.of(400, "error.gl.taxCode.notEffectiveOnDate", code, txDate.toString());
        }
        return resolved;
    }

    @Override
    public TaxPreviewResponse previewTax(Long legalEntityId, String taxCode, LocalDate txDate,
                                         BigDecimal amount, boolean inclusive) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        GlSetting setting = settingMapper.selectEffective(tenantId, entityId, txDate);
        RoundingMode mode = GlTaxCalculator.parseRoundingMode(setting == null ? "DOWN" : setting.getTaxRoundingMode());
        GlTaxCode resolved = resolveTaxCode(tenantId, taxCode, txDate);
        GlTaxCalculator.TaxBreakdown b = inclusive
                ? GlTaxCalculator.fromInclusive(amount, resolved, mode)
                : GlTaxCalculator.fromExclusive(amount, resolved, mode);
        TaxPreviewResponse res = new TaxPreviewResponse();
        res.setTaxCode(resolved.getCode());
        res.setTaxCodeName(resolved.getName());
        res.setTransactionDate(txDate);
        res.setBaseAmount(b.baseAmount());
        res.setFullTaxAmount(b.fullTaxAmount());
        res.setDeductibleTaxAmount(b.deductibleTaxAmount());
        res.setNonDeductibleTaxAmount(b.nonDeductibleTaxAmount());
        res.setGrossAmount(b.grossAmount());
        res.setExpenseAmount(b.expenseAmount());
        res.setAppliedRate(b.appliedRate());
        res.setDeductibleRatio(b.deductibleRatio());
        return res;
    }

    @Override
    public List<MasterHistoryView> listMasterHistory(Long legalEntityId, String masterType, int limit) {
        String tenantId = scopeService.requireTenantId();
        Long entityId = scopeService.requireLegalEntityAccess(legalEntityId);
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 500));
        LambdaQueryWrapper<GlMasterHistory> q = new LambdaQueryWrapper<GlMasterHistory>()
                .eq(GlMasterHistory::getTenantId, tenantId)
                .and(w -> w.eq(GlMasterHistory::getLegalEntityId, entityId)
                        .or().isNull(GlMasterHistory::getLegalEntityId))
                .orderByDesc(GlMasterHistory::getChangedAt)
                .orderByDesc(GlMasterHistory::getId)
                .last("LIMIT " + safeLimit);
        if (masterType != null && !masterType.isBlank()) {
            q.eq(GlMasterHistory::getMasterType, masterType.trim());
        }
        return historyMapper.selectList(q).stream().map(h -> {
            MasterHistoryView v = new MasterHistoryView();
            v.setId(h.getId());
            v.setLegalEntityId(h.getLegalEntityId());
            v.setMasterType(h.getMasterType());
            v.setMasterId(h.getMasterId());
            v.setOperation(h.getOperation());
            v.setBeforeJson(h.getBeforeJson());
            v.setAfterJson(h.getAfterJson());
            v.setChangedBy(h.getChangedBy());
            v.setChangedByName(h.getChangedByName());
            v.setChangedAt(h.getChangedAt());
            v.setReason(h.getReason());
            return v;
        }).toList();
    }

    @Override
    public int defaultFiscalYearStartMonth() {
        return FiscalYears.startMonth(systemConfigService);
    }

    private AccountView toAccountView(String tenantId, GlAccount a) {
        return toAccountView(a, accountMapper.countPostedLines(tenantId, a.getId()) > 0);
    }

    private AccountView toAccountView(GlAccount a, boolean usedInPostedEntry) {
        AccountView v = new AccountView();
        v.setId(a.getId());
        v.setLegalEntityId(a.getLegalEntityId());
        v.setCode(a.getCode());
        v.setName(a.getName());
        v.setNameKana(a.getNameKana());
        v.setCategory(a.getCategory());
        v.setDisplaySection(a.getDisplaySection());
        v.setNormalBalance(a.getNormalBalance());
        v.setSubledgerType(a.getSubledgerType());
        v.setDefaultTaxCode(a.getDefaultTaxCode());
        v.setEtaxAccountCode(a.getEtaxAccountCode());
        v.setDetailStatementType(a.getDetailStatementType());
        v.setValidFrom(a.getValidFrom());
        v.setValidTo(a.getValidTo());
        v.setSortOrder(a.getSortOrder());
        v.setEnabled(a.getEnabled());
        v.setUsedInPostedEntry(usedInPostedEntry);
        v.setHasEtaxCode(a.getEtaxAccountCode() != null && !a.getEtaxAccountCode().isBlank());
        v.setVersion(a.getVersion());
        return v;
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }

    private static GlSetting copySetting(GlSetting s) {
        GlSetting c = new GlSetting();
        c.setId(s.getId());
        c.setTenantId(s.getTenantId());
        c.setLegalEntityId(s.getLegalEntityId());
        c.setEffectiveFrom(s.getEffectiveFrom());
        c.setBookkeepingStartDate(s.getBookkeepingStartDate());
        c.setAutoPostingStartDate(s.getAutoPostingStartDate());
        c.setTaxAccountingMethod(s.getTaxAccountingMethod());
        c.setTaxPayerType(s.getTaxPayerType());
        c.setTaxCalculationMethod(s.getTaxCalculationMethod());
        c.setSmallAmountExceptionEnabled(s.getSmallAmountExceptionEnabled());
        c.setTaxRoundingMode(s.getTaxRoundingMode());
        c.setNormalBusinessCycleMonths(s.getNormalBusinessCycleMonths());
        c.setNormalBusinessCycleDays(s.getNormalBusinessCycleDays());
        c.setVersion(s.getVersion());
        return c;
    }

    private static GlPeriod copyPeriod(GlPeriod p) {
        GlPeriod c = new GlPeriod();
        c.setId(p.getId());
        c.setTenantId(p.getTenantId());
        c.setLegalEntityId(p.getLegalEntityId());
        c.setPeriodNumber(p.getPeriodNumber());
        c.setName(p.getName());
        c.setStartDate(p.getStartDate());
        c.setEndDate(p.getEndDate());
        c.setStatus(p.getStatus());
        c.setFinalizedAt(p.getFinalizedAt());
        c.setFinalizedBy(p.getFinalizedBy());
        c.setTaxFiledDate(p.getTaxFiledDate());
        c.setVersion(p.getVersion());
        return c;
    }

    private static GlAccount copyAccount(GlAccount a) {
        GlAccount c = new GlAccount();
        c.setId(a.getId());
        c.setTenantId(a.getTenantId());
        c.setLegalEntityId(a.getLegalEntityId());
        c.setCode(a.getCode());
        c.setName(a.getName());
        c.setNameKana(a.getNameKana());
        c.setCategory(a.getCategory());
        c.setDisplaySection(a.getDisplaySection());
        c.setNormalBalance(a.getNormalBalance());
        c.setSubledgerType(a.getSubledgerType());
        c.setDefaultTaxCode(a.getDefaultTaxCode());
        c.setEtaxAccountCode(a.getEtaxAccountCode());
        c.setDetailStatementType(a.getDetailStatementType());
        c.setValidFrom(a.getValidFrom());
        c.setValidTo(a.getValidTo());
        c.setSortOrder(a.getSortOrder());
        c.setEnabled(a.getEnabled());
        c.setVersion(a.getVersion());
        return c;
    }
}
