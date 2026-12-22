package com.ses.service.approval;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.NotificationLinks;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.SysUser;
import com.ses.entity.UserOrganization;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserOrganizationMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalNotificationKeys;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 承認中stepのSLA超過を検出し、上位責任者へ個別通知するサービス。 */
@lombok.extern.slf4j.Slf4j
@Service
@RequiredArgsConstructor
public class ApprovalSlaService {

    private final ApprovalRequestMapper approvalRequestMapper;
    private final UserOrganizationMapper userOrganizationMapper;
    private final SysUserMapper sysUserMapper;
    private final NotificationService notificationService;
    private final ObjectMapper objectMapper;

    /**
     * 判定時刻が期限を厳密に超えた申請だけを通知する。
     * 期限ちょうどはまだ超過ではなく、NULL SLAは期限なしとして無視する。
     */
    @Transactional(rollbackFor = Exception.class)
    public int escalateOverdue(LocalDateTime asOf) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        LocalDateTime now = asOf == null ? LocalDateTime.now() : asOf;
        List<ApprovalRequest> requests = approvalRequestMapper.selectList(
                new LambdaQueryWrapper<ApprovalRequest>()
                        .eq(ApprovalRequest::getTenantId, tenantId)
                        .eq(ApprovalRequest::getStatus, "in_review")
                        .isNotNull(ApprovalRequest::getCurrentStepStartedAt));
        List<Long> tenantAdminIds = tenantAdminIds(tenantId);
        int notified = 0;
        for (ApprovalRequest request : requests) {
            RouteStepGroup step = currentStep(request);
            if (step == null || step.slaHours() == null || request.getCurrentStepStartedAt() == null) {
                continue;
            }
            LocalDateTime deadline = request.getCurrentStepStartedAt().plusHours(step.slaHours());
            if (!now.isAfter(deadline)) {
                continue;
            }
            int round = request.getRoundNo() == null ? 1 : request.getRoundNo();
            String dedupeKey = ApprovalNotificationKeys.slaOverdue(request.getId(), round,
                    request.getCurrentStep());
            for (Long recipientId : resolveRecipients(request, step.approverUserIds(),
                    now.toLocalDate(), tenantId, tenantAdminIds)) {
                notificationService.publishToUser(recipientId, "APPROVAL_SLA_ESCALATED",
                        "承認stepのSLA超過",
                        message(request, deadline), NotificationLinks.approvalToHandle(request.getId()), dedupeKey, "approval");
                notified++;
            }
        }
        return notified;
    }

    private RouteStepGroup currentStep(ApprovalRequest request) {
        try {
            RouteSnapshot snapshot = objectMapper.readValue(request.getRouteSnapshotJson(), RouteSnapshot.class);
            return snapshot.steps().stream()
                    .filter(step -> step.stepNo() == request.getCurrentStep())
                    .findFirst().orElse(null);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("承認route snapshotの読込に失敗しました", e);
        }
    }

    /**
     * SLA超過の宛先解決（#853）。
     * 承認者の上長（manager_user_id）が未設定・無効・承認者本人だと、その承認者分は
     * 誰にも届かず滞留がサイレントに見逃されていた。組織トップ層は上長NULLが通常運用のため、
     * 上長で覆えない承認者がいる場合は tenant管理者（申請者本人を除く）へフォールバックし、
     * 管理者もいなければ承認者本人へリマインドする。宛先ゼロで静かに破棄せず warn を残す。
     */
    private Set<Long> resolveRecipients(ApprovalRequest request, List<Long> approverIds,
                                        LocalDate asOf, String tenantId, List<Long> tenantAdminIds) {
        List<Long> approvers = approverIds == null ? List.of()
                : approverIds.stream().filter(Objects::nonNull).distinct().toList();
        Set<Long> recipients = new LinkedHashSet<>();
        List<Long> uncoveredApprovers = new java.util.ArrayList<>();
        if (!approvers.isEmpty()) {
            List<UserOrganization> assignments = userOrganizationMapper.selectList(
                    new LambdaQueryWrapper<UserOrganization>()
                            .eq(UserOrganization::getTenantId, tenantId)
                            .in(UserOrganization::getUserId, approvers)
                            .eq(UserOrganization::getPrimaryFlag, 1)
                            .le(UserOrganization::getValidFrom, asOf)
                            .and(w -> w.isNull(UserOrganization::getValidTo)
                                    .or().ge(UserOrganization::getValidTo, asOf)));
            java.util.Map<Long, Long> managerByApprover = new java.util.HashMap<>();
            if (assignments != null) {
                for (UserOrganization assignment : assignments) {
                    managerByApprover.putIfAbsent(assignment.getUserId(), assignment.getManagerUserId());
                }
            }
            for (Long approverId : approvers) {
                Long managerId = managerByApprover.get(approverId);
                if (managerId == null || approvers.contains(managerId) || !isActive(managerId, tenantId)) {
                    uncoveredApprovers.add(approverId);
                } else {
                    recipients.add(managerId);
                }
            }
        }
        if (approvers.isEmpty() || !uncoveredApprovers.isEmpty()) {
            Set<Long> fallback = new LinkedHashSet<>();
            for (Long adminId : tenantAdminIds) {
                // 申請者本人に加え、滞留している承認者本人（管理者兼務）へも
                // エスカレーションを送らない。他の管理者がいればそちらへ届く。
                if (!Objects.equals(adminId, request.getApplicantId())
                        && !approvers.contains(adminId)) {
                    fallback.add(adminId);
                }
            }
            if (fallback.isEmpty()) {
                // 管理者で覆えない場合は承認者本人へリマインドし、少なくとも滞留を可視化する。
                for (Long approverId : approvers) {
                    if (isActive(approverId, tenantId)) {
                        fallback.add(approverId);
                    }
                }
            }
            // トップ層の上長NULLは通常運用で、走査のたびに出るため warn ではなく info（#853）。
            log.info("[承認SLA] 上長で覆えない承認者がいるためフォールバック宛先へ通知します: "
                            + "requestId={} approverIds={} uncoveredApproverIds={} fallbackRecipientIds={}",
                    request.getId(), approvers, uncoveredApprovers, fallback);
            recipients.addAll(fallback);
        }
        if (recipients.isEmpty()) {
            log.warn("[承認SLA] SLA超過通知の宛先を解決できませんでした: requestId={} approverIds={}",
                    request.getId(), approvers);
        }
        return recipients;
    }

    /** tenant内の有効な管理者（フォールバック宛先。ApprovalNotificationServiceと同一条件）。 */
    private List<Long> tenantAdminIds(String tenantId) {
        List<SysUser> admins = sysUserMapper.selectList(new LambdaQueryWrapper<SysUser>()
                .eq(SysUser::getTenantId, tenantId)
                .eq(SysUser::getRole, "管理者")
                .eq(SysUser::getStatus, 1));
        return admins == null ? List.of()
                : admins.stream().map(SysUser::getId).filter(Objects::nonNull).toList();
    }

    private boolean isActive(Long userId, String tenantId) {
        SysUser user = sysUserMapper.selectByIdAndTenant(userId, tenantId);
        return user != null && Objects.equals(user.getStatus(), 1);
    }

    private String message(ApprovalRequest request, LocalDateTime deadline) {
        // #537: 申請種別コードも付け、表示時に閲覧者の言語の表示名へ写す。
        // 手組みのJSON文字列にすると番号・種別の記号で壊れるため、ObjectMapperで書く。
        try {
            return objectMapper.writeValueAsString(List.of(
                    "notification.msg.APPROVAL_SLA_ESCALATED.withType",
                    String.valueOf(request.getRequestNo()), String.valueOf(request.getCurrentStep()),
                    String.valueOf(deadline),
                    request.getRequestType() == null ? "" : request.getRequestType()));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("承認SLA通知のJSONシリアライズに失敗しました", e);
        }
    }
}
