package com.ses.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.dto.compliance.LimitationAssessmentDto;
import com.ses.entity.ComplianceFinding;
import com.ses.entity.Contract;
import com.ses.entity.ContractComplianceProfile;
import com.ses.entity.SysUser;
import com.ses.mapper.ComplianceFindingMapper;
import com.ses.mapper.ContractComplianceProfileMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.ComplianceDeadlineService;
import com.ses.service.NotificationService;
import com.ses.service.compliance.ComplianceFindingStore;
import com.ses.service.compliance.LimitationDateService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.MessageSource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * T065 B2: 期限・リスク運用。
 *  - 90/60/30日前のdeadline通知: finding.due_date基準。各段階（90/60/30）は初回の該当時のみ
 *    （dedupeKey=finding+段階+宛先userで1回。同一期限・同一段階の重複通知なし）。
 *  - 抵触日そのものの通知（#1222）: 正しく登録された契約には指摘が無いため、finding経由では
 *    知らせられない。稼動中・準備中の派遣契約を直接見て、抵触日（登録値優先、無ければ計算値）の
 *    90/60/30日前と、過ぎた後も続いている契約を通知する。期間制限の対象外は除く。
 *  - 宛先は担当営業（contract.sales_user_id）とHRユーザーの個人指定（design §5.3。組織一斉にしない）。
 *  - EXCEPTION_APPROVEDのexception_expires_at超過をOPENへ戻す（期限切れ例外承認の失効）。
 *  - 契約行が無い／論理削除済みのfindingは通知せず閉じる（#1223。削除時に閉じるのが本筋で、
 *    これは既に残っている行への防御）。判定は契約行の存在とdeleted_flagだけで行い、
 *    担当営業・要員等の関連ownership不一致（論理削除等）では閉じない。その場合も通知は
 *    少なくともHRへ落とす。抵触日通知の母集団も同じくownershipで絞らない。
 *  - 抵触日未入力ではfinding（due_date=計算値）と抵触日通知（計算値）が同じ日付・段階・宛先に
 *    なるため、両経路でdedupeKeyを共有し1件だけ送る。登録値と計算値が食い違うmismatchは
 *    日付が異なるので両方送る（同一契約×事業所/組織×抵触日×段階×宛先で1件）。
 *  - 通知文は内部コードではなく表示名のmessage keyで作る（#1223）。題名・本文とも
 *    key形式で保存し、表示時に閲覧者の言語で解決する（#1230）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ComplianceDeadlineServiceImpl implements ComplianceDeadlineService {

    /** 通知段階（日）。降順。各段階は初回該当時に1回だけ通知する。 */
    static final int[] STAGES_DAYS = {90, 60, 30};

    private static final String NOTIFICATION_TYPE = "COMPLIANCE_DEADLINE";
    private static final String MENU_KEY = "compliance";
    private static final String STAGE_OVERDUE = "OVERDUE";

    private static final String CODE_MISSING_WORKPLACE = "MISSING_WORKPLACE_LIMITATION_DATE";
    private static final String CODE_MISSING_ORGANIZATION = "MISSING_ORGANIZATION_LIMITATION_DATE";
    private static final String CODE_LIMITATION_MISMATCH = "LIMITATION_DATE_MISMATCH";

    /** 抵触日の種類（dedupeKeyと表示名keyの区別用）。 */
    private static final String LIMITATION_WORKPLACE = "WORKPLACE";
    private static final String LIMITATION_ORGANIZATION = "ORGANIZATION";

    /**
     * due_dateを持つfindingコードの表示名key（画面の表示名に合わせた短い名前）。
     * 画面用keyには {0} を含むものがあり、そのまま通知文へ入れるとプレースホルダが残るため、
     * 通知用に分ける。未知のコードは内部名を出さず汎用名にする。
     */
    private static final Map<String, String> FINDING_LABEL_KEYS = Map.of(
            "MISSING_WORKPLACE_LIMITATION_DATE", "compliance.deadline.label.missingWorkplaceLimitationDate",
            "MISSING_ORGANIZATION_LIMITATION_DATE", "compliance.deadline.label.missingOrganizationLimitationDate",
            "LIMITATION_DATE_MISMATCH", "compliance.deadline.label.limitationDateMismatch",
            "DEADLINE_DOCUMENT_DELIVERY", "compliance.deadline.label.deadlineDocumentDelivery",
            "DEADLINE_DISPATCH_NOTICE", "compliance.deadline.label.deadlineDispatchNotice",
            "LABOR_AGREEMENT_EXPIRED", "compliance.deadline.label.laborAgreementExpired",
            "LABOR_AGREEMENT_WAGE_YEAR_STALE", "compliance.deadline.label.laborAgreementWageYearStale",
            "CLIENT_TREATMENT_INFO_MISSING", "compliance.deadline.label.clientTreatmentInfoMissing",
            "DISPATCH_TREATMENT_STATEMENT_MISSING", "compliance.deadline.label.dispatchTreatmentStatementMissing");

    private final ComplianceFindingMapper findingMapper;
    private final ContractMapper contractMapper;
    private final ContractComplianceProfileMapper profileMapper;
    private final SysUserMapper sysUserMapper;
    private final com.ses.mapper.NotificationMapper notificationMapper;
    private final NotificationService notificationService;
    private final LimitationDateService limitationDateService;
    private final MessageSource messageSource;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int process(LocalDateTime asOf) {
        AccountingTenantContextHolder.requireTenantContext();
        int notified = 0;
        notified += expireExceptions(asOf);
        notified += notifyDeadlines(asOf);
        notified += notifyLimitationDates(asOf);
        return notified;
    }

    /** EXCEPTION_APPROVEDで有効期限を超過したfindingをOPENへ戻す。 */
    private int expireExceptions(LocalDateTime asOf) {
        List<ComplianceFinding> expired = findingMapper.selectList(
                new LambdaQueryWrapper<ComplianceFinding>()
                        .eq(ComplianceFinding::getTenantId, AccountingTenantContextHolder.requireTenantContext())
                        .eq(ComplianceFinding::getStatus, ComplianceFindingStore.STATUS_EXCEPTION_APPROVED)
                        .isNotNull(ComplianceFinding::getExceptionExpiresAt)
                        .lt(ComplianceFinding::getExceptionExpiresAt, asOf));
        int count = 0;
        for (ComplianceFinding finding : expired) {
            finding.setStatus(ComplianceFindingStore.STATUS_OPEN);
            int rows = findingMapper.updateById(finding);
            if (rows > 0) {
                count++;
                log.info("[compliance deadline] 例外承認が失効しOPENへ戻しました findingId={}", finding.getId());
            }
        }
        return count;
    }

    /** due_dateが90/60/30日前に該当するfindingへ、担当営業＋HRへ個人通知する（段階ごと1回）。 */
    private int notifyDeadlines(LocalDateTime asOf) {
        LocalDate today = asOf.toLocalDate();
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        List<ComplianceFinding> targets = findingMapper.selectList(
                new LambdaQueryWrapper<ComplianceFinding>()
                        .eq(ComplianceFinding::getTenantId, tenantId)
                        .in(ComplianceFinding::getStatus, ComplianceFindingStore.STATUS_OPEN,
                                ComplianceFindingStore.STATUS_ACKNOWLEDGED, ComplianceFindingStore.STATUS_IN_PROGRESS)
                        .isNotNull(ComplianceFinding::getDueDate));
        if (targets.isEmpty()) {
            return 0;
        }
        Set<Long> contractIds = new LinkedHashSet<>();
        targets.forEach(f -> contractIds.add(f.getContractId()));
        // 閉じる判定は契約行の存在・deleted_flagだけ（ownership取得と分離）。
        // 担当営業・要員等が論理削除されても契約が生きていれば閉じず、宛先はHRへ落とす。
        List<Contract> contracts = contractMapper.selectByIdsForComplianceDeadline(
                new ArrayList<>(contractIds), tenantId);
        Map<Long, Contract> byContract = new HashMap<>();
        contracts.forEach(c -> byContract.put(c.getId(), c));

        List<SysUser> hrUsers = hrUsers(tenantId);

        int notified = 0;
        for (ComplianceFinding finding : targets) {
            Contract contract = byContract.get(finding.getContractId());
            if (contract == null) {
                // 契約行が無い／論理削除済みの指摘（#1223）。通知せず閉じる。契約番号も開き先も無いため。
                closeFinding(finding, "契約が削除されたため自動解消");
                continue;
            }
            long daysUntil = ChronoUnit.DAYS.between(today, finding.getDueDate());
            if (daysUntil <= 0) {
                continue;
            }
            List<Long> recipients = recipients(contract, hrUsers, tenantId);
            Integer stageDays = stageFor(daysUntil);
            if (stageDays == null) {
                continue;
            }
            for (Long userId : recipients) {
                if (publish(finding, contract, stageDays, userId)) {
                    notified++;
                }
            }
        }
        return notified;
    }

    /**
     * 抵触日そのものの通知（#1222）。指摘の有無によらず、稼動中・準備中の派遣契約の
     * 事業所単位・組織単位（個人単位）の抵触日を見る。登録値があれば登録値、無ければ計算値。
     * 90/60/30日前は段階ごとに1回、過ぎた後も派遣が続いている契約は超過として1回知らせる。
     * dedupeKeyに抵触日そのものを含むため、抵触日が変われば新しい日付で改めて知らせる。
     */
    private int notifyLimitationDates(LocalDateTime asOf) {
        LocalDate today = asOf.toLocalDate();
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        // 母集団も関連ownershipで絞らない。担当営業・要員等が論理削除された稼動中・準備中
        // 派遣契約でも抵触日通知を落とさず、宛先解決で少なくともHRへ送る。
        List<Contract> contracts = contractMapper.selectDispatchContractsForComplianceDeadline(tenantId);
        if (contracts.isEmpty()) {
            return 0;
        }
        Map<Long, ContractComplianceProfile> profiles = new HashMap<>();
        profileMapper.selectList(new LambdaQueryWrapper<ContractComplianceProfile>()
                        .in(ContractComplianceProfile::getContractId,
                                contracts.stream().map(Contract::getId).toList()))
                .forEach(p -> profiles.putIfAbsent(p.getContractId(), p));
        List<SysUser> hrUsers = hrUsers(tenantId);
        Map<String, List<Long>> legacyFindingIds = legacyLimitationFindingIds(contracts, tenantId);

        int notified = 0;
        for (Contract contract : contracts) {
            LimitationAssessmentDto assessment =
                    limitationDateService.assess(contract, profiles.get(contract.getId()));
            if (assessment == null || !assessment.isDispatch() || assessment.isExempt()) {
                continue;
            }
            LocalDate workplaceDate = assessment.getManualWorkplaceDate() != null
                    ? assessment.getManualWorkplaceDate() : assessment.getWorkplaceDate();
            LocalDate organizationDate = assessment.getManualOrganizationDate() != null
                    ? assessment.getManualOrganizationDate() : assessment.getOrganizationDate();
            List<Long> recipients = null;
            for (Map.Entry<String, LocalDate> entry : limitationDates(workplaceDate, organizationDate)) {
                String stage = limitationStage(today, entry.getValue(), assessment.getDispatchEndDate());
                if (stage == null) {
                    continue;
                }
                if (recipients == null) {
                    recipients = recipients(contract, hrUsers, tenantId);
                }
                List<Long> sameDateFindingIds = legacyFindingIds.getOrDefault(
                        limitationKey(contract.getId(), entry.getKey(), entry.getValue()), List.of());
                for (Long userId : recipients) {
                    if (publishLimitation(contract, entry.getKey(), entry.getValue(), stage, userId,
                            sameDateFindingIds)) {
                        notified++;
                    }
                }
            }
        }
        return notified;
    }

    private List<Map.Entry<String, LocalDate>> limitationDates(LocalDate workplaceDate, LocalDate organizationDate) {
        List<Map.Entry<String, LocalDate>> dates = new ArrayList<>(2);
        if (workplaceDate != null) {
            dates.add(Map.entry(LIMITATION_WORKPLACE, workplaceDate));
        }
        if (organizationDate != null) {
            dates.add(Map.entry(LIMITATION_ORGANIZATION, organizationDate));
        }
        return dates;
    }

    /**
     * 抵触日に対する段階。90日より先は無し、過ぎていれば派遣が続いている場合だけ超過。
     * 「続いている」は派遣終了日（profile優先、無ければ契約終了日）が今日以降、または未設定。
     */
    private String limitationStage(LocalDate today, LocalDate limitationDate, LocalDate dispatchEndDate) {
        long daysUntil = ChronoUnit.DAYS.between(today, limitationDate);
        if (daysUntil <= 0) {
            boolean continuing = dispatchEndDate == null || !dispatchEndDate.isBefore(today);
            return continuing ? STAGE_OVERDUE : null;
        }
        Integer stageDays = stageFor(daysUntil);
        return stageDays == null ? null : String.valueOf(stageDays);
    }

    /**
     * banded staging（P3-R3）: 各段階は期限が当該window（(次段階, 自段階]）へ入った時のみ1回発火する。
     * 例: 90日前段階=(60,90]、60日前段階=(30,60]、30日前段階=(0,30]。
     * これにより「期限3日先のfindingが90日前通知と同時に3通発火する」catch-upを防ぐ。
     */
    private Integer stageFor(long daysUntil) {
        for (int i = 0; i < STAGES_DAYS.length; i++) {
            int stageDays = STAGES_DAYS[i];
            int lowerBound = i + 1 < STAGES_DAYS.length ? STAGES_DAYS[i + 1] : 0;
            if (daysUntil <= stageDays && daysUntil > lowerBound) {
                return stageDays;
            }
        }
        return null;
    }

    private List<SysUser> hrUsers(String tenantId) {
        return sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId)
                .eq(SysUser::getRole, "HR")
                .eq(SysUser::getStatus, 1));
    }

    /** 担当営業（tenant内に存在する場合だけ）とHR。同一人物が両方に当たっても1回だけ。 */
    private List<Long> recipients(Contract contract, List<SysUser> hrUsers, String tenantId) {
        Set<Long> recipients = new LinkedHashSet<>();
        if (contract.getSalesUserId() != null
                && sysUserMapper.selectByIdAndTenant(contract.getSalesUserId(), tenantId) != null) {
            recipients.add(contract.getSalesUserId());
        }
        for (SysUser hr : hrUsers) {
            recipients.add(hr.getId());
        }
        return new ArrayList<>(recipients);
    }

    private void closeFinding(ComplianceFinding finding, String note) {
        finding.setStatus(ComplianceFindingStore.STATUS_RESOLVED);
        finding.setResolutionNote(note);
        if (findingMapper.updateById(finding) > 0) {
            log.info("[compliance deadline] 削除済み契約のfindingを閉じました findingId={} contractId={}",
                    finding.getId(), finding.getContractId());
        }
    }

    private boolean publish(ComplianceFinding finding, Contract contract, int stageDays, Long userId) {
        String labelKey = FINDING_LABEL_KEYS.getOrDefault(finding.getCode(),
                "compliance.deadline.label.unknown");
        // #1230: 生成時の言語で解決して保存せず、題名・本文ともkey形式で保存する。
        // 指摘名は表示名でなく文言keyのまま引数に入れ、表示時に解決する。
        String title = com.ses.service.notification.NotificationMessageText.keyForm("compliance.deadline.notification.title");
        String message = com.ses.service.notification.NotificationMessageText.keyForm("compliance.deadline.notification.message",
                contractNo(contract), labelKey, stageDays, finding.getDueDate());
        String kind = limitationKind(finding);
        // 抵触日系findingは抵触日通知とdedupeKeyを共有する。未入力時はdue_date（計算値）と
        // 抵触日通知の日付（計算値）が一致し、同一段階・同一宛先ではどちらか1件だけ送る。
        // mismatchはdue_date（計算値）と登録値が異なるためキーが分かれ、両方送られる。
        String dedupeKey = kind != null
                ? limitationDedupeKey(contract.getId(), kind, finding.getDueDate(),
                        String.valueOf(stageDays), userId)
                : "COMPLIANCE_DEADLINE:" + finding.getId() + ":" + stageDays + ":user:" + userId;
        return publishOnce(userId, title, message, contract.getId(), dedupeKey);
    }

    private boolean publishLimitation(Contract contract, String kind, LocalDate limitationDate,
                                      String stage, Long userId, List<Long> sameDateFindingIds) {
        // 共有dedupeKey導入前にfinding経由で送られた同一日付・同一段階・同一宛先の通知が
        // あれば二重に送らない（旧キーはfinding単位）。超過段階はfinding経由では送られない
        // ため対象外。日付が異なるmismatchはsameDateFindingIdsに入らないので両方送る。
        if (!STAGE_OVERDUE.equals(stage)) {
            for (Long findingId : sameDateFindingIds) {
                String legacyKey = "COMPLIANCE_DEADLINE:" + findingId + ":" + stage + ":user:" + userId;
                if (notificationExists(legacyKey, userId)) {
                    return false;
                }
            }
        }
        String kindLabelKey = LIMITATION_WORKPLACE.equals(kind)
                ? "compliance.deadline.limitation.workplace"
                : "compliance.deadline.limitation.organization";
        String title = com.ses.service.notification.NotificationMessageText.keyForm("compliance.deadline.limitation.title");
        String message = STAGE_OVERDUE.equals(stage)
                ? com.ses.service.notification.NotificationMessageText.keyForm("compliance.deadline.limitation.overdueMessage",
                        contractNo(contract), kindLabelKey, limitationDate)
                : com.ses.service.notification.NotificationMessageText.keyForm("compliance.deadline.limitation.message",
                        contractNo(contract), kindLabelKey, stage, limitationDate);
        String dedupeKey = limitationDedupeKey(contract.getId(), kind, limitationDate, stage, userId);
        return publishOnce(userId, title, message, contract.getId(), dedupeKey);
    }

    /** 抵触日系findingの種類。mismatchはコードだけでは区別できないためfingerprintの接頭辞で見る。 */
    private String limitationKind(ComplianceFinding finding) {
        if (CODE_MISSING_WORKPLACE.equals(finding.getCode())) {
            return LIMITATION_WORKPLACE;
        }
        if (CODE_MISSING_ORGANIZATION.equals(finding.getCode())) {
            return LIMITATION_ORGANIZATION;
        }
        if (CODE_LIMITATION_MISMATCH.equals(finding.getCode()) && finding.getConditionFingerprint() != null) {
            if (finding.getConditionFingerprint().startsWith("workplace:")) {
                return LIMITATION_WORKPLACE;
            }
            if (finding.getConditionFingerprint().startsWith("org:")) {
                return LIMITATION_ORGANIZATION;
            }
        }
        return null;
    }

    private String limitationKey(Long contractId, String kind, LocalDate limitationDate) {
        return contractId + ":" + kind + ":" + limitationDate;
    }

    /** finding経由・抵触日通知の両経路で共有するdedupeKey（契約×種類×抵触日×段階×宛先）。 */
    private String limitationDedupeKey(Long contractId, String kind, LocalDate limitationDate,
                                       String stage, Long userId) {
        return "COMPLIANCE_LIMITATION_DATE:" + contractId + ":" + kind
                + ":" + limitationDate + ":" + stage + ":user:" + userId;
    }

    /**
     * 抵触日系findingを契約×種類×due_dateで引ける形にする（旧dedupeKey既送分の判定用）。
     * 解消済みでも既送通知は残るため状態では絞らない。既送かどうかは宛先ごとに通知の有無で見る。
     */
    private Map<String, List<Long>> legacyLimitationFindingIds(List<Contract> contracts, String tenantId) {
        Map<String, List<Long>> byKey = new HashMap<>();
        findingMapper.selectList(new LambdaQueryWrapper<ComplianceFinding>()
                        .eq(ComplianceFinding::getTenantId, tenantId)
                        .in(ComplianceFinding::getContractId,
                                contracts.stream().map(Contract::getId).toList())
                        .in(ComplianceFinding::getCode, CODE_MISSING_WORKPLACE,
                                CODE_MISSING_ORGANIZATION, CODE_LIMITATION_MISMATCH)
                        .isNotNull(ComplianceFinding::getDueDate))
                .forEach(finding -> {
                    String kind = limitationKind(finding);
                    if (kind != null) {
                        byKey.computeIfAbsent(
                                        limitationKey(finding.getContractId(), kind, finding.getDueDate()),
                                        key -> new ArrayList<>())
                                .add(finding.getId());
                    }
                });
        return byKey;
    }

    private boolean notificationExists(String dedupeKey, Long userId) {
        Long existing = notificationMapper.selectCount(new LambdaQueryWrapper<com.ses.entity.Notification>()
                .eq(com.ses.entity.Notification::getTenantId, AccountingTenantContextHolder.requireTenantContext())
                .eq(com.ses.entity.Notification::getDedupeKey, dedupeKey + "#u" + userId));
        return existing != null && existing > 0;
    }

    private boolean publishOnce(Long userId, String title, String message, Long contractId, String dedupeKey) {
        String linkUrl = com.ses.common.constant.NotificationLinks.contract(contractId);
        // NotificationServiceImplは重複を内部的に握りつぶすため、存在チェックで「新規発行か」を判定する。
        // DBのUNIQUE(dedupe_key)が最終的な冪等保証であり、このチェックは戻り値（発行件数）の正確化のため。
        if (notificationExists(dedupeKey, userId)) {
            return false;
        }
        notificationService.publishToUser(userId, NOTIFICATION_TYPE, title, message, linkUrl, dedupeKey, MENU_KEY);
        return true;
    }

    /** 契約番号。未採番の行でも「?」にせず契約IDで特定できるようにする。 */
    private String contractNo(Contract contract) {
        return contract.getContractNo() != null && !contract.getContractNo().isBlank()
                ? contract.getContractNo() : "#" + contract.getId();
    }

    private String message(String key, Object... args) {
        return messageSource.getMessage(key, args, key, Locale.JAPANESE);
    }
}
