package com.ses.service.labor;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.constant.NotificationLinks;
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
import java.util.HashMap;
import java.util.HashSet;
import java.util.stream.Collectors;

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

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.CandidateMapper candidateMapper;

    @Override
    public List<LaborDeadlineDto> list(Integer withinDays, Boolean noticeRequiredOnly,
                                       Boolean conversionOnly, Boolean undeliveredOnly,
                                       LocalDate today) {
        assertCanView();
        LocalDate date = today == null ? LocalDate.now() : today;
        boolean manager = StatusConstants.ROLE_MANAGER.equals(SecurityUtils.currentRole());
        // マネージャーには予告・無期転換・交付の値を出さないため、その値での
        // 絞り込みも効かせない（#1394）。効かせると、該当者がいても「いません」に
        // なったり、交付済みの人まで未交付として出たりして誤解を招く。
        boolean noticeOnly = !manager && Boolean.TRUE.equals(noticeRequiredOnly);
        boolean conversionOnlyFilter = !manager && Boolean.TRUE.equals(conversionOnly);
        boolean undeliveredOnlyFilter = !manager && Boolean.TRUE.equals(undeliveredOnly);
        Map<Long, List<LaborCondition>> byEngineer = confirmedByEngineer();
        // 一覧で1件ごとにDBを読まない: 要員・判断・交付記録をまとめて読む
        Map<Long, Engineer> engineers = byEngineer.isEmpty() ? Map.of()
                : engineerMapper.selectBatchIds(byEngineer.keySet()).stream()
                        .collect(Collectors.toMap(Engineer::getId, e -> e, (a, b) -> a));
        Map<Long, List<LaborContractDecision>> decisions = decisionsByEngineer(byEngineer);
        Set<Long> deliveredConditionIds = deliveredConditionIds(byEngineer);
        // 申込み済みかどうかは管理者・HRだけに出す（#1392）。
        Map<Long, LocalDate> conversionAppliedDates = manager
                ? Map.of() : conversionAppliedDates(byEngineer);
        List<LaborDeadlineDto> result = new ArrayList<>();
        for (Map.Entry<Long, List<LaborCondition>> entry : byEngineer.entrySet()) {
            Long engineerId = entry.getKey();
            Engineer engineer = engineers.get(engineerId);
            // 定時処理（runDeadlineReminders）と揃え、退社済みの要員は期限一覧に出さない（#1501）。
            if (engineer == null || engineer.getResignedAt() != null
                    || "BP".equals(engineer.getEmploymentType())) {
                continue;
            }
            if (manager) {
                try {
                    dataScopeService.assertAllowedEngineer(engineerId);
                } catch (BusinessException e) {
                    continue;
                }
            }
            List<LaborContractDecision> engineerDecisions =
                    decisions.getOrDefault(engineerId, List.of());
            LaborDeadlineCalculator.Result calc = LaborDeadlineCalculator.calculate(
                    entry.getValue(), latestCoolingJudgment(engineerDecisions));
            LaborCondition latest = calc.latest();
            if (latest == null) {
                continue;
            }
            // 判断は今の契約の版に付いたものだけを見る。前の契約の「更新する」を
            // 引き継ぐと、更新後の契約が判断済みに見えてしまう。
            LaborContractDecision decision =
                    latestDecision(engineerDecisions, entry.getValue(), latest);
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
                // 同じ契約のどの版に付いた申込みでも「記録済み」と分かるようにする。
                LocalDate appliedDate = entry.getValue().stream()
                        .filter(v -> sameContract(v, latest))
                        .map(v -> conversionAppliedDates.get(v.getId()))
                        .filter(java.util.Objects::nonNull)
                        .max(Comparator.naturalOrder()).orElse(null);
                dto.setConversionApplied(appliedDate != null
                        || entry.getValue().stream()
                                .filter(v -> sameContract(v, latest))
                                .anyMatch(v -> conversionAppliedDates.containsKey(v.getId())));
                dto.setConversionAppliedDate(appliedDate);
                dto.setCoolingNeedsConfirmation(calc.coolingNeedsConfirmation());
                dto.setNoticeDelivered(deliveredConditionIds.contains(latest.getId()));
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
            if (noticeOnly
                    && !Boolean.TRUE.equals(dto.getNonRenewalNoticeRequired())) {
                continue;
            }
            if (conversionOnlyFilter
                    && !Boolean.TRUE.equals(dto.getConversionApplicable())) {
                continue;
            }
            // 未交付の絞り込みは最新版だけでなく全ての版を見る（#1351）。
            // 今の版が未交付でも先の版を渡してあると漏れるため。移行の版は除く。
            if (undeliveredOnlyFilter
                    && entry.getValue().stream()
                            .filter(v -> !LaborCondition.REASON_MIGRATION
                                    .equals(v.getRevisionReason()))
                            .allMatch(v -> deliveredConditionIds.contains(v.getId()))) {
                continue;
            }
            result.add(dto);
        }
        if (undeliveredOnlyFilter
                && withinDays == null && !noticeOnly
                && !conversionOnlyFilter) {
            result.addAll(undeliveredCandidates());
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
        // 雇止め予告の証拠になる日付なので、あり得ない前後・未来の日は断る（#1395）。
        if (request.getNotifiedDate() != null
                && request.getNotifiedDate().isAfter(LocalDate.now())) {
            throw BusinessException.of(400, "laborDeadline.error.notifiedDateFuture");
        }
        if (request.getCertificateRequestedDate() != null
                && request.getCertificateDeliveredDate() != null
                && request.getCertificateDeliveredDate()
                        .isBefore(request.getCertificateRequestedDate())) {
            throw BusinessException.of(400,
                    "laborDeadline.error.certificateDeliveredBeforeRequested");
        }
        // 画面を開いた時点の最新判断と今の最新を比べる（#1496）。2人の同時保存で黙って入れ替わるのを防ぐ。
        if (request.getExpectedLatestDecisionId() != null) {
            if (condition.getEngineerId() != null
                    && engineerMapper.selectByIdForUpdate(condition.getEngineerId()) == null) {
                throw BusinessException.of(404, "error.scope.notFound");
            }
            Long currentLatestId = currentLatestDecisionIdForUpdate(condition);
            long actualLatestId = currentLatestId == null ? 0L : currentLatestId;
            if (!request.getExpectedLatestDecisionId().equals(actualLatestId)) {
                throw BusinessException.of(409, "laborDeadline.error.decisionConflict");
            }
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
            // 判断と理由が直前と同じなら、判断した人と日はそのまま引き継ぐ。
            LaborContractDecision previous = latestDecision(condition.getId());
            boolean unchanged = previous != null
                    && request.getCoolingJudgment().equals(previous.getCoolingJudgment())
                    && java.util.Objects.equals(blankToNull(request.getCoolingJudgmentDetail()),
                            blankToNull(previous.getCoolingJudgmentDetail()));
            entity.setCoolingJudgedBy(unchanged ? previous.getCoolingJudgedBy() : SecurityUtils.currentUserId());
            entity.setCoolingJudgedDate(unchanged ? previous.getCoolingJudgedDate() : LocalDate.now());
        }
        entity.setVersion(0);
        decisionMapper.insert(entity);
        return decisionMapper.selectById(entity.getId());
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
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
    public LaborContractDecision latestDecision(Long laborConditionId) {
        assertAdminOrHr();
        LaborCondition condition = requireCondition(laborConditionId);
        if (condition.getEngineerId() == null) {
            return null;
        }
        List<LaborCondition> versions = confirmedByEngineer()
                .getOrDefault(condition.getEngineerId(), List.of());
        List<LaborContractDecision> decisions = decisionsByEngineer(Map.of(condition.getEngineerId(), versions))
                .getOrDefault(condition.getEngineerId(), List.of());
        return latestDecision(decisions, versions, condition);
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
        if (LaborCondition.TERM_INDEFINITE.equals(condition.getTermType())) {
            throw BusinessException.of(409,
                    "laborDeadline.error.conversionAlreadyIndefinite");
        }
        assertConversionNotRecorded(condition);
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

    /**
     * 同じ契約の無期転換の申込みを2回記録させない（#1392）。
     * 要員の行を lock してから現在読み取り（FOR UPDATE）で確かめることで、
     * 保存ボタンの二度押しや同時送信でも申込みと無期の下書きは1件だけになる。
     * 対象でないと計算された人でも申込み自体は断らない（#1393）ため、
     * ここで見るのは「既に記録済みか」だけである。
     */
    private void assertConversionNotRecorded(LaborCondition condition) {
        // lock は LaborConditionServiceImpl.lockPerson と同じ要員行で行う。
        if (engineerMapper.selectByIdForUpdate(condition.getEngineerId()) == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        Set<Long> sameContractIds = conditionMapper.selectList(
                        new LambdaQueryWrapper<LaborCondition>()
                                .eq(LaborCondition::getTenantId, tenantId())
                                .eq(LaborCondition::getEngineerId, condition.getEngineerId())
                                .eq(LaborCondition::getStatus, LaborCondition.STATUS_CONFIRMED))
                .stream()
                .filter(v -> sameContract(v, condition))
                .map(LaborCondition::getId)
                .collect(Collectors.toCollection(HashSet::new));
        sameContractIds.add(condition.getId());
        List<LaborConversionApplication> applications = conversionMapper.selectList(
                new LambdaQueryWrapper<LaborConversionApplication>()
                        .eq(LaborConversionApplication::getTenantId, tenantId())
                        .in(LaborConversionApplication::getLaborConditionId, sameContractIds)
                        .last("FOR UPDATE"));
        // 申込み記録が無くても、無期転換の下書き・確定版が既にあれば二重に作らない。
        // 下書きを削除した場合は（論理削除で見えなくなるため）記録し直せる。
        boolean conversionVersionExists = !conditionMapper.selectList(
                new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .eq(LaborCondition::getEngineerId, condition.getEngineerId())
                        .in(LaborCondition::getPreviousId, sameContractIds)
                        .eq(LaborCondition::getRevisionReason, LaborCondition.REASON_CONVERSION)
                        .in(LaborCondition::getStatus,
                                LaborCondition.STATUS_DRAFT, LaborCondition.STATUS_CONFIRMED)
                        .last("FOR UPDATE")).isEmpty();
        // 申込みが阻むのは、その下書き（確定後は確定版）が残っている場合だけ。
        // 下書きを削除した申込みは行が残っていても記録し直せる
        // （削除済みの下書きは論理削除で見えなくなる）。
        Set<Long> liveConditionIds = liveConditionIds(applications);
        boolean applicationRecorded = applications.stream()
                .anyMatch(application -> isConversionStillRecorded(application,
                        liveConditionIds));
        if (applicationRecorded || conversionVersionExists) {
            throw BusinessException.of(409,
                    "laborDeadline.error.conversionAlreadyRecorded");
        }
    }

    /**
     * 申込みが今も有効か。下書きへの参照が無い記録は従来どおり有効として扱い、
     * 参照先の下書き・確定版が削除されて見えなくなった記録だけを
     * 「記録し直せる」ものとして扱う。
     */
    private static boolean isConversionStillRecorded(
            LaborConversionApplication application, Set<Long> liveConditionIds) {
        return application.getDraftLaborConditionId() == null
                || liveConditionIds.contains(application.getDraftLaborConditionId());
    }

    /** 申込み群が参照する労働条件版のうち、削除されずに残っているものの ID。 */
    private Set<Long> liveConditionIds(List<LaborConversionApplication> applications) {
        Set<Long> draftIds = applications.stream()
                .map(LaborConversionApplication::getDraftLaborConditionId)
                .filter(java.util.Objects::nonNull)
                .collect(Collectors.toCollection(HashSet::new));
        if (draftIds.isEmpty()) {
            return Set.of();
        }
        return conditionMapper.selectList(new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .in(LaborCondition::getId, draftIds))
                .stream().map(LaborCondition::getId)
                .collect(Collectors.toCollection(HashSet::new));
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
        Map<Long, List<LaborCondition>> byEngineer = confirmedByEngineer();
        Map<Long, Engineer> engineers = byEngineer.isEmpty() ? Map.of()
                : engineerMapper.selectBatchIds(byEngineer.keySet()).stream()
                        .collect(Collectors.toMap(Engineer::getId, e -> e, (a, b) -> a));
        Map<Long, List<LaborContractDecision>> decisions = decisionsByEngineer(byEngineer);
        for (Map.Entry<Long, List<LaborCondition>> entry : byEngineer.entrySet()) {
            Engineer engineer = engineers.get(entry.getKey());
            if (engineer == null || engineer.getResignedAt() != null
                    || "BP".equals(engineer.getEmploymentType())) {
                continue;
            }
            List<LaborContractDecision> engineerDecisions =
                    decisions.getOrDefault(entry.getKey(), List.of());
            LaborDeadlineCalculator.Result calc = LaborDeadlineCalculator.calculate(
                    entry.getValue(), latestCoolingJudgment(engineerDecisions));
            LaborCondition latest = calc.latest();
            // 前の契約の判断で今の契約の通知を止めない。
            LaborContractDecision decision = latest == null ? null
                    : latestDecision(engineerDecisions, entry.getValue(), latest);
            if (decision != null && !"UNDER_REVIEW".equals(decision.getDecision())) {
                continue;
            }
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
            String link = NotificationLinks.LABOR_CONTRACT_DEADLINES;
            String dedupe = "CONTRACT_DEADLINE:" + latest.getId() + ":"
                    + dueStages.get(dueStages.size() - 1);
            // #1494: 題名・本文とも文言key形式で保存し、表示時に閲覧者の言語で解決する。
            noticeService.notifyRole(StatusConstants.ROLE_HR, "LABOR_CONTRACT_DEADLINE",
                    com.ses.service.notification.NotificationMessageText.keyForm(
                            "notification.title.LABOR_CONTRACT_DEADLINE"),
                    com.ses.service.notification.NotificationMessageText.keyForm(
                            "notification.msg.LABOR_CONTRACT_DEADLINE"),
                    link, dedupe);
            sent++;
            if (days <= 45 && decision == null) {
                // 30日前の予告期限を過ぎてから気付くことが無いよう管理者にも出す。
                noticeService.notifyRole(StatusConstants.ROLE_ADMIN, "LABOR_CONTRACT_DEADLINE",
                        com.ses.service.notification.NotificationMessageText.keyForm(
                                "notification.title.LABOR_CONTRACT_DEADLINE.admin"),
                        com.ses.service.notification.NotificationMessageText.keyForm(
                                "notification.msg.LABOR_CONTRACT_DEADLINE.admin"),
                        link, dedupe + ":ADMIN");
            }
        }
        return sent;
    }

    /**
     * 内定候補者（要員登録前）で通知書が未交付の人（#1351）。労働契約を結ぶ日が
     * 内定の日になるため、要員と同じく渡し漏れの一覧に出す。マネージャーには出さない
     * （候補者の範囲が定義されておらず、交付状態も見せないため）。
     */
    private List<LaborDeadlineDto> undeliveredCandidates() {
        List<LaborCondition> confirmed = conditionMapper.selectList(
                new LambdaQueryWrapper<LaborCondition>()
                        .eq(LaborCondition::getTenantId, tenantId())
                        .eq(LaborCondition::getStatus, LaborCondition.STATUS_CONFIRMED)
                        .isNull(LaborCondition::getEngineerId)
                        .isNotNull(LaborCondition::getCandidateId)
                        .ne(LaborCondition::getRevisionReason,
                                LaborCondition.REASON_MIGRATION)
                        .orderByAsc(LaborCondition::getEffectiveFrom)
                        .orderByAsc(LaborCondition::getId));
        if (confirmed.isEmpty()) {
            return List.of();
        }
        Set<Long> delivered = deliveryMapper.selectList(
                        new LambdaQueryWrapper<DocumentDelivery>()
                                .eq(DocumentDelivery::getTenantId, tenantId())
                                .in(DocumentDelivery::getLaborConditionId,
                                        confirmed.stream().map(LaborCondition::getId).toList())
                                .eq(DocumentDelivery::getDocumentType,
                                        LaborNoticeServiceImpl.TYPE))
                .stream().map(DocumentDelivery::getLaborConditionId)
                .collect(Collectors.toCollection(HashSet::new));
        Map<Long, List<LaborCondition>> byCandidate = new LinkedHashMap<>();
        for (LaborCondition condition : confirmed) {
            byCandidate.computeIfAbsent(condition.getCandidateId(), k -> new ArrayList<>())
                    .add(condition);
        }
        List<LaborDeadlineDto> rows = new ArrayList<>();
        for (Map.Entry<Long, List<LaborCondition>> entry : byCandidate.entrySet()) {
            List<LaborCondition> versions = entry.getValue();
            if (versions.stream().allMatch(v -> delivered.contains(v.getId()))) {
                continue;
            }
            LaborCondition latest = versions.get(versions.size() - 1);
            LaborDeadlineDto dto = new LaborDeadlineDto();
            dto.setLaborConditionId(latest.getId());
            dto.setCandidateId(entry.getKey());
            if (candidateMapper != null) {
                com.ses.entity.Candidate candidate =
                        candidateMapper.selectByIdForTenant(entry.getKey(), tenantId());
                dto.setCandidateName(candidate == null ? null : candidate.getName());
            }
            dto.setTermType(latest.getTermType());
            dto.setContractStartDate(latest.getContractStartDate());
            dto.setContractEndDate(latest.getContractEndDate());
            dto.setNoticeDelivered(false);
            dto.setOverdue(false);
            rows.add(dto);
        }
        return rows;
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

    /**
     * 今の契約（最新版と同じ契約期間・期間の定めの版）に付いた最新の判断。
     * 契約の途中の変更版は同じ契約として扱い、更新・無期転換で契約が
     * 変われば前の判断は引き継がない。判断は id 昇順で渡すこと。
     */
    private static LaborContractDecision latestDecision(
            List<LaborContractDecision> decisions, List<LaborCondition> versions,
            LaborCondition latest) {
        Set<Long> currentContractIds = versions.stream()
                .filter(v -> sameContract(v, latest))
                .map(LaborCondition::getId)
                .collect(Collectors.toCollection(HashSet::new));
        LaborContractDecision found = null;
        for (LaborContractDecision decision : decisions) {
            if (currentContractIds.contains(decision.getLaborConditionId())) {
                found = decision;
            }
        }
        return found;
    }

    /** 同じ契約に付いた最新の判断IDを現在読み取り（FOR UPDATE）で返す（#1496）。 */
    private Long currentLatestDecisionIdForUpdate(LaborCondition condition) {
        Set<Long> sameContractIds = new HashSet<>();
        sameContractIds.add(condition.getId());
        if (condition.getEngineerId() != null) {
            conditionMapper.selectList(new LambdaQueryWrapper<LaborCondition>()
                            .eq(LaborCondition::getTenantId, tenantId())
                            .eq(LaborCondition::getEngineerId, condition.getEngineerId())
                            .eq(LaborCondition::getStatus, LaborCondition.STATUS_CONFIRMED)
                            .last("FOR UPDATE"))
                    .stream()
                    .filter(v -> sameContract(v, condition))
                    .map(LaborCondition::getId)
                    .forEach(sameContractIds::add);
        }
        List<LaborContractDecision> decisions = decisionMapper.selectList(
                new LambdaQueryWrapper<LaborContractDecision>()
                        .eq(LaborContractDecision::getTenantId, tenantId())
                        .in(LaborContractDecision::getLaborConditionId, sameContractIds)
                        .orderByDesc(LaborContractDecision::getId)
                        .last("LIMIT 1 FOR UPDATE"));
        return decisions.isEmpty() ? null : decisions.get(0).getId();
    }

    private static boolean sameContract(LaborCondition version, LaborCondition latest) {
        if (version.getId() != null && version.getId().equals(latest.getId())) {
            return true;
        }
        return latest.getContractStartDate() != null
                && latest.getContractStartDate().equals(version.getContractStartDate())
                && java.util.Objects.equals(latest.getContractEndDate(),
                        version.getContractEndDate())
                && java.util.Objects.equals(latest.getTermType(), version.getTermType());
    }

    /**
     * クーリング判断は契約をまたぐ通算の判断なので、判断が付いた最新の版から読む。
     * 判断は id 昇順で渡すこと。
     */
    private static String latestCoolingJudgment(List<LaborContractDecision> decisions) {
        String found = null;
        for (LaborContractDecision decision : decisions) {
            if (decision.getCoolingJudgment() != null) {
                found = decision.getCoolingJudgment();
            }
        }
        return found;
    }

    /** 全要員の判断を1回の読取で得る（要員ごとに id 昇順）。 */
    private Map<Long, List<LaborContractDecision>> decisionsByEngineer(
            Map<Long, List<LaborCondition>> byEngineer) {
        List<Long> conditionIds = byEngineer.values().stream().flatMap(List::stream)
                .map(LaborCondition::getId).toList();
        if (conditionIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, Long> engineerByCondition = new HashMap<>();
        byEngineer.forEach((engineerId, versions) -> versions.forEach(
                v -> engineerByCondition.put(v.getId(), engineerId)));
        Map<Long, List<LaborContractDecision>> byEngineerDecisions = new HashMap<>();
        for (LaborContractDecision decision : decisionMapper.selectList(
                new LambdaQueryWrapper<LaborContractDecision>()
                        .eq(LaborContractDecision::getTenantId, tenantId())
                        .in(LaborContractDecision::getLaborConditionId, conditionIds)
                        .orderByAsc(LaborContractDecision::getId))) {
            Long engineerId = engineerByCondition.get(decision.getLaborConditionId());
            if (engineerId != null) {
                byEngineerDecisions.computeIfAbsent(engineerId, k -> new ArrayList<>())
                        .add(decision);
            }
        }
        return byEngineerDecisions;
    }

    /** 交付記録のある労働条件版の集合を1回の読取で得る。 */
    private Set<Long> deliveredConditionIds(Map<Long, List<LaborCondition>> byEngineer) {
        List<Long> conditionIds = byEngineer.values().stream().flatMap(List::stream)
                .map(LaborCondition::getId).toList();
        if (conditionIds.isEmpty()) {
            return Set.of();
        }
        return deliveryMapper.selectList(new LambdaQueryWrapper<DocumentDelivery>()
                        .eq(DocumentDelivery::getTenantId, tenantId())
                        .in(DocumentDelivery::getLaborConditionId, conditionIds)
                        .eq(DocumentDelivery::getDocumentType, LaborNoticeServiceImpl.TYPE))
                .stream().map(DocumentDelivery::getLaborConditionId)
                .collect(Collectors.toCollection(HashSet::new));
    }

    /** 無期転換の申込みが付いた版ID→申込日を1回の読取で得る（#1392）。 */
    private Map<Long, LocalDate> conversionAppliedDates(
            Map<Long, List<LaborCondition>> byEngineer) {
        List<Long> conditionIds = byEngineer.values().stream().flatMap(List::stream)
                .map(LaborCondition::getId).toList();
        if (conditionIds.isEmpty()) {
            return Map.of();
        }
        Map<Long, LocalDate> byCondition = new HashMap<>();
        List<LaborConversionApplication> applications = conversionMapper.selectList(
                new LambdaQueryWrapper<LaborConversionApplication>()
                        .eq(LaborConversionApplication::getTenantId, tenantId())
                        .in(LaborConversionApplication::getLaborConditionId, conditionIds));
        // 下書きを削除した申込みは「申込み済み」と出さない。記録し直せるよう
        // 画面のボタンも戻す（applyConversion の判定と揃える）。
        Set<Long> liveConditionIds = liveConditionIds(applications);
        for (LaborConversionApplication application : applications) {
            if (!isConversionStillRecorded(application, liveConditionIds)) {
                continue;
            }
            // 申込日が空の記録でも「記録済み」と分かるよう、キーは必ず入れる。
            byCondition.merge(application.getLaborConditionId(),
                    application.getAppliedDate() == null
                            ? LocalDate.MIN : application.getAppliedDate(),
                    (a, b) -> a.isAfter(b) ? a : b);
        }
        byCondition.replaceAll((id, date) -> LocalDate.MIN.equals(date) ? null : date);
        return byCondition;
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
