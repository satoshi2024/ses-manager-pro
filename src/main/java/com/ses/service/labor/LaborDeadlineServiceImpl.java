package com.ses.service.labor;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.StatusConstants;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.labor.LaborConversionRequest;
import com.ses.dto.labor.LaborDeadlineDto;
import com.ses.dto.labor.LaborDecisionRequest;
import com.ses.entity.DocumentDelivery;
import com.ses.entity.Engineer;
import com.ses.entity.LaborCondition;
import com.ses.entity.LaborContractDecision;
import com.ses.entity.LaborConversionApplication;
import com.ses.mapper.DocumentDeliveryMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LaborConditionMapper;
import com.ses.mapper.LaborContractDecisionMapper;
import com.ses.mapper.LaborConversionApplicationMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.security.DataScopeService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 雇用契約の期限・更新判断・無期転換（#1259 MR-06）。
 * 権限: 管理者・HRは全部、マネージャーは自分の範囲の人の終了日と判断の状態だけ、
 * 営業には出さない。本人へは自動で送らない。
 */
@Service
@RequiredArgsConstructor
public class LaborDeadlineServiceImpl implements LaborDeadlineService {

    private final LaborConditionMapper conditionMapper;
    private final LaborContractDecisionMapper decisionMapper;
    private final LaborConversionApplicationMapper conversionMapper;
    private final DocumentDeliveryMapper deliveryMapper;
    private final EngineerMapper engineerMapper;
    private final DataScopeService dataScopeService;
    private final LaborConditionService laborConditionService;
    private final LaborNoticeServiceImpl noticeService;

    @Override
    public List<LaborDeadlineDto> list(Integer withinDays, Boolean noticeRequiredOnly,
                                       Boolean conversionOnly, Boolean undeliveredOnly,
                                       LocalDate today) {
        assertCanView();
        LocalDate date = today == null ? LocalDate.now() : today;
        boolean manager = StatusConstants.ROLE_MANAGER.equals(SecurityUtils.currentRole());
        Map<Long, List<LaborCondition>> byEngineer = confirmedByEngineer();
        List<LaborDeadlineDto> result = new ArrayList<>();
        for (Map.Entry<Long, List<LaborCondition>> entry : byEngineer.entrySet()) {
            Long engineerId = entry.getKey();
            Engineer engineer = engineerMapper.selectById(engineerId);
            if (engineer == null || "BP".equals(engineer.getEmploymentType())) {
                continue;
            }
            if (manager) {
                try {
                    dataScopeService.assertAllowedEngineer(engineerId);
                } catch (BusinessException e) {
                    continue;
                }
            }
            LaborContractDecision decision = latestDecision(entry.getValue());
            String coolingJudgment = decision == null ? null : decision.getCoolingJudgment();
            LaborDeadlineCalculator.Result calc =
                    LaborDeadlineCalculator.calculate(entry.getValue(), coolingJudgment);
            LaborCondition latest = calc.latest();
            if (latest == null) {
                continue;
            }
            LaborDeadlineDto dto = new LaborDeadlineDto();
            dto.setLaborConditionId(latest.getId());
            dto.setEngineerId(engineerId);
            dto.setEngineerName(engineer.getFullName());
            dto.setTermType(latest.getTermType());
            dto.setContractEndDate(latest.getContractEndDate());
            dto.setDecision(decision == null ? null : decision.getDecision());
            if (!manager) {
                dto.setContractStartDate(latest.getContractStartDate());
                dto.setContinuousStartDate(calc.continuousStartDate());
                dto.setRenewalCount(calc.renewalCount());
                dto.setNonRenewalNoticeRequired(calc.nonRenewalNoticeRequired());
                dto.setNonRenewalNoticeDeadline(calc.nonRenewalNoticeDeadline());
                dto.setConversionApplicable(calc.conversionApplicable());
                dto.setConversionEligibleFrom(calc.conversionEligibleFrom());
                dto.setCoolingNeedsConfirmation(calc.coolingNeedsConfirmation());
                dto.setNoticeDelivered(isDelivered(latest.getId()));
            }
            if (latest.getContractEndDate() != null) {
                long days = ChronoUnit.DAYS.between(date, latest.getContractEndDate());
                dto.setDaysUntilEnd(days);
                dto.setOverdue(days < 0
                        && LaborCondition.TERM_FIXED.equals(latest.getTermType()));
            } else {
                dto.setOverdue(false);
            }
            if (withinDays != null && (dto.getDaysUntilEnd() == null
                    || dto.getDaysUntilEnd() > withinDays)) {
                continue;
            }
            if (Boolean.TRUE.equals(noticeRequiredOnly)
                    && !Boolean.TRUE.equals(dto.getNonRenewalNoticeRequired())) {
                continue;
            }
            if (Boolean.TRUE.equals(conversionOnly)
                    && !Boolean.TRUE.equals(dto.getConversionApplicable())) {
                continue;
            }
            if (Boolean.TRUE.equals(undeliveredOnly)
                    && (LaborCondition.REASON_MIGRATION.equals(latest.getRevisionReason())
                    || Boolean.TRUE.equals(dto.getNoticeDelivered()))) {
                continue;
            }
            result.add(dto);
        }
        // 終わりを過ぎた有期で次の版が無い人を一番上へ。次に終了日の近い順。
        result.sort(Comparator
                .comparing((LaborDeadlineDto d) -> !Boolean.TRUE.equals(d.getOverdue()))
                .thenComparing(LaborDeadlineDto::getContractEndDate,
                        Comparator.nullsLast(Comparator.naturalOrder())));
        return result;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborContractDecision saveDecision(LaborDecisionRequest request) {
        assertAdminOrHr();
        if (request == null || request.getLaborConditionId() == null
                || request.getDecision() == null
                || !Set.of("RENEW", "NOT_RENEW", "UNDER_REVIEW").contains(request.getDecision())) {
            throw BusinessException.of(400, "laborDeadline.error.invalidDecision");
        }
        LaborCondition condition = requireCondition(request.getLaborConditionId());
        if (request.getCoolingJudgment() != null
                && !Set.of("RESET", "CONTINUOUS").contains(request.getCoolingJudgment())) {
            throw BusinessException.of(400, "laborDeadline.error.invalidCoolingJudgment");
        }
        LaborContractDecision entity = new LaborContractDecision();
        entity.setTenantId(tenantId());
        entity.setLaborConditionId(condition.getId());
        entity.setEngineerId(condition.getEngineerId());
        entity.setDecision(request.getDecision());
        entity.setWorkerWish(request.getWorkerWish());
        entity.setNotifiedDate(request.getNotifiedDate());
        entity.setNotifiedMethod(request.getNotifiedMethod());
        entity.setReason(request.getReason());
        entity.setAssigneeUserId(request.getAssigneeUserId() == null
                ? SecurityUtils.currentUserId() : request.getAssigneeUserId());
        entity.setNonRenewalNoticeDate(request.getNonRenewalNoticeDate());
        entity.setCertificateRequestedDate(request.getCertificateRequestedDate());
        entity.setCertificateDeliveredDate(request.getCertificateDeliveredDate());
        entity.setCoolingJudgment(request.getCoolingJudgment());
        entity.setCoolingJudgmentDetail(request.getCoolingJudgmentDetail());
        if (request.getCoolingJudgment() != null) {
            entity.setCoolingJudgedBy(SecurityUtils.currentUserId());
            entity.setCoolingJudgedDate(LocalDate.now());
        }
        entity.setVersion(0);
        decisionMapper.insert(entity);
        return decisionMapper.selectById(entity.getId());
    }

    @Override
    public List<LaborContractDecision> listDecisions(Long laborConditionId) {
        assertAdminOrHr();
        return decisionMapper.selectList(new LambdaQueryWrapper<LaborContractDecision>()
                .eq(LaborContractDecision::getTenantId, tenantId())
                .eq(laborConditionId != null, LaborContractDecision::getLaborConditionId,
                        laborConditionId)
                .orderByDesc(LaborContractDecision::getId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public LaborConversionApplication applyConversion(LaborConversionRequest request) {
        assertAdminOrHr();
        if (request == null || request.getLaborConditionId() == null
                || request.getAppliedDate() == null) {
            throw BusinessException.of(400, "laborDeadline.error.conversionAppliedDateRequired");
        }
        LaborCondition condition = requireCondition(request.getLaborConditionId());
        if (condition.getEngineerId() == null) {
            throw BusinessException.of(400, "laborDeadline.error.conversionEngineerRequired");
        }
        // 申し込めるかどうかで申込み自体を断らない。受け付けたら無期転換の下書きを作る。
        LocalDate indefiniteStart = request.getIndefiniteStartDate() == null
                ? (condition.getContractEndDate() == null ? LocalDate.now()
                        : condition.getContractEndDate().plusDays(1))
                : request.getIndefiniteStartDate();
        com.ses.dto.labor.LaborConditionDto draft = laborConditionService.copyAsNewDraft(
                condition.getId(), LaborCondition.REASON_CONVERSION, indefiniteStart);
        // 下書きを無期へ直す（契約終了日なし）。
        com.ses.dto.labor.LaborConditionSaveRequest update =
                new com.ses.dto.labor.LaborConditionSaveRequest();
        org.springframework.beans.BeanUtils.copyProperties(draft, update);
        update.setTermType(LaborCondition.TERM_INDEFINITE);
        update.setContractStartDate(indefiniteStart);
        update.setContractEndDate(null);
        update.setEffectiveFrom(indefiniteStart);
        update.setEffectiveTo(null);
        update.setContractConclusionDate(request.getReceivedDate() == null
                ? request.getAppliedDate() : request.getReceivedDate());
        update.setVersion(draft.getVersion());
        draft = laborConditionService.updateDraft(draft.getId(), update);

        LaborConversionApplication entity = new LaborConversionApplication();
        entity.setTenantId(tenantId());
        entity.setLaborConditionId(condition.getId());
        entity.setEngineerId(condition.getEngineerId());
        entity.setAppliedDate(request.getAppliedDate());
        entity.setReceivedDate(request.getReceivedDate());
        entity.setIndefiniteStartDate(indefiniteStart);
        entity.setDraftLaborConditionId(draft.getId());
        entity.setStatus("RECEIVED");
        entity.setRemarks(request.getRemarks());
        entity.setVersion(0);
        conversionMapper.insert(entity);
        return conversionMapper.selectById(entity.getId());
    }

    @Override
    public List<LaborConversionApplication> listConversions() {
        assertAdminOrHr();
        return conversionMapper.selectList(new LambdaQueryWrapper<LaborConversionApplication>()
                .eq(LaborConversionApplication::getTenantId, tenantId())
                .orderByDesc(LaborConversionApplication::getId));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int runDeadlineReminders(LocalDate today) {
        LocalDate date = today == null ? LocalDate.now() : today;
        int sent = 0;
        for (Map.Entry<Long, List<LaborCondition>> entry : confirmedByEngineer().entrySet()) {
            Engineer engineer = engineerMapper.selectById(entry.getKey());
            if (engineer == null || engineer.getResignedAt() != null
                    || "BP".equals(engineer.getEmploymentType())) {
                continue;
            }
            LaborContractDecision decision = latestDecision(entry.getValue());
            if (decision != null && !"UNDER_REVIEW".equals(decision.getDecision())) {
                continue;
            }
            LaborDeadlineCalculator.Result calc = LaborDeadlineCalculator.calculate(
                    entry.getValue(), decision == null ? null : decision.getCoolingJudgment());
            LaborCondition latest = calc.latest();
            if (latest == null || !LaborCondition.TERM_FIXED.equals(latest.getTermType())
                    || latest.getContractEndDate() == null) {
                continue;
            }
            // 次の版（無期転換・更新の確定版）が既にあれば対象外。latestがそれ自体のため、
            // 終了日を過ぎて次の版が無い場合も含め、ここでは最新版の終わりで判定する。
            long days = ChronoUnit.DAYS.between(date, latest.getContractEndDate());
            List<String> dueStages = new ArrayList<>();
            if (days <= 90) dueStages.add("DAYS_90");
            if (days <= 60) dueStages.add("DAYS_60");
            if (days <= 45) dueStages.add("DAYS_45");
            if (dueStages.isEmpty()) {
                continue;
            }
            // 既に過ぎている段階はまとめて1回だけ出す（全段階を記録して通知は1回）。
            boolean anyNew = false;
            for (String stage : dueStages) {
                if (noticeService.markReminder(latest.getId(), "CONTRACT_DEADLINE", stage)) {
                    anyNew = true;
                }
            }
            if (!anyNew) {
                continue;
            }
            String link = "/labor-contract-deadlines";
            String dedupe = "CONTRACT_DEADLINE:" + latest.getId() + ":"
                    + dueStages.get(dueStages.size() - 1);
            noticeService.notifyRole(StatusConstants.ROLE_HR, "LABOR_CONTRACT_DEADLINE",
                    "雇用契約の終わりが近づいています",
                    "有期契約の更新判断の期限が近づいています。雇用契約の期限を確認してください。",
                    link, dedupe);
            sent++;
            if (days <= 45 && decision == null) {
                // 30日前の予告期限を過ぎてから気付くことが無いよう管理者にも出す。
                noticeService.notifyRole(StatusConstants.ROLE_ADMIN, "LABOR_CONTRACT_DEADLINE",
                        "雇用契約の更新判断が未記録です",
                        "有期契約の終わりまで45日以内で、更新判断が記録されていません。",
                        link, dedupe + ":ADMIN");
            }
        }
        return sent;
    }

    private Map<Long, List<LaborCondition>> confirmedByEngineer() {
        List<LaborCondition> confirmed = conditionMapper.selectList(
                new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .eq(LaborCondition::getStatus, LaborCondition.STATUS_CONFIRMED)
                        .isNotNull(LaborCondition::getEngineerId)
                        .orderByAsc(LaborCondition::getEffectiveFrom));
        Map<Long, List<LaborCondition>> byEngineer = new LinkedHashMap<>();
        for (LaborCondition condition : confirmed) {
            byEngineer.computeIfAbsent(condition.getEngineerId(), k -> new ArrayList<>())
                    .add(condition);
        }
        return byEngineer;
    }

    private LaborContractDecision latestDecision(List<LaborCondition> versions) {
        List<Long> ids = versions.stream().map(LaborCondition::getId).toList();
        if (ids.isEmpty()) {
            return null;
        }
        return decisionMapper.selectOne(new LambdaQueryWrapper<LaborContractDecision>()
                .eq(LaborContractDecision::getTenantId, tenantId())
                .in(LaborContractDecision::getLaborConditionId, ids)
                .orderByDesc(LaborContractDecision::getId)
                .last("LIMIT 1"));
    }

    private boolean isDelivered(Long conditionId) {
        return deliveryMapper.selectCount(new LambdaQueryWrapper<DocumentDelivery>()
                .eq(DocumentDelivery::getTenantId, tenantId())
                .eq(DocumentDelivery::getLaborConditionId, conditionId)
                .eq(DocumentDelivery::getDocumentType, LaborNoticeServiceImpl.TYPE)) > 0;
    }

    private LaborCondition requireCondition(Long id) {
        LaborCondition condition = id == null ? null : conditionMapper.selectOne(
                new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .eq(LaborCondition::getId, id));
        if (condition == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        if (condition.getEngineerId() != null) {
            dataScopeService.assertAllowedEngineer(condition.getEngineerId());
        }
        return condition;
    }

    private void assertCanView() {
        String role = SecurityUtils.currentRole();
        if (!StatusConstants.ROLE_ADMIN.equals(role) && !StatusConstants.ROLE_HR.equals(role)
                && !StatusConstants.ROLE_MANAGER.equals(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private void assertAdminOrHr() {
        String role = SecurityUtils.currentRole();
        if (!StatusConstants.ROLE_ADMIN.equals(role) && !StatusConstants.ROLE_HR.equals(role)) {
            throw BusinessException.of(403, "error.forbidden");
        }
    }

    private String tenantId() {
        return AccountingTenantContextHolder.requireTenantContext();
    }
}
