package com.ses.service.lifecycle.impl;

import com.ses.entity.LifecycleCase;
import com.ses.entity.LifecycleTask;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.lifecycle.LifecycleNotificationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * ライフサイクル通知サービス実装
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LifecycleNotificationServiceImpl implements LifecycleNotificationService {

    /** 二者確認の確認者になれるrole（LifecycleDualConfirmationAttemptService の確認者の述語と同じ）。 */
    private static final List<String> DUAL_CONFIRMER_ROLES = List.of("管理者", "HR");

    private final NotificationService notificationService;
    private final SysUserMapper sysUserMapper;

    @Override
    public void notifyTaskDueSoon(LifecycleTask task, LifecycleCase lcCase, long daysLeft) {
        String dedupeKey = String.format("lifecycle-task-due-soon-%d-%s", task.getId(), task.getDueDate());
        // #1230: 題名・本文ともkey形式で保存し、閲覧者の言語で解決する。
        String title = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.LIFECYCLE_TASK_DUE_SOON.title", task.getTaskName(), daysLeft);
        String message = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.LIFECYCLE_TASK_DUE_SOON",
                lcCase.getTitle(), lcCase.getCaseNo(), task.getTaskName(), task.getDueDate());
        String link = com.ses.common.constant.NotificationLinks.lifecycle(lcCase.getId());

        if (task.getAssigneeUserId() != null) {
            publishToRecipient(task.getAssigneeUserId(), lcCase, "TASK_DUE_SOON", title, message, link, dedupeKey);
        } else {
            // #797: 宛先未指定のpublishは破棄されるため、未割当タスクは管理者・HRへ送る。
            publishToFallbackRecipients(lcCase, "TASK_DUE_SOON", title, message, link, dedupeKey);
        }
    }

    @Override
    public void notifyTaskOverdue(LifecycleTask task, LifecycleCase lcCase, long daysOverdue) {
        String today = LocalDate.now().toString();
        String dedupeKey = String.format("lifecycle-task-overdue-%d-%s", task.getId(), today);
        String title = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.LIFECYCLE_TASK_OVERDUE.title", task.getTaskName(), daysOverdue);
        String message = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.LIFECYCLE_TASK_OVERDUE",
                lcCase.getTitle(), lcCase.getCaseNo(), task.getTaskName(), task.getDueDate());
        String link = com.ses.common.constant.NotificationLinks.lifecycle(lcCase.getId());

        if (task.getAssigneeUserId() != null) {
            publishToRecipient(task.getAssigneeUserId(), lcCase, "TASK_OVERDUE", title, message, link, dedupeKey);
        }
        if (lcCase.getApplicantUserId() != null && !lcCase.getApplicantUserId().equals(task.getAssigneeUserId())) {
            publishToRecipient(lcCase.getApplicantUserId(), lcCase, "TASK_OVERDUE", title, message, link, dedupeKey + "-applicant");
        }
    }

    @Override
    public void notifyCaseBlocked(LifecycleCase lcCase, List<LifecycleTask> blockingTasks) {
        String today = LocalDate.now().toString();
        String dedupeKey = String.format("lifecycle-case-blocked-%d-%s", lcCase.getId(), today);
        String taskNames = blockingTasks.stream().map(LifecycleTask::getTaskName).collect(Collectors.joining("、"));
        String title = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.CASE_BLOCKED.title", lcCase.getTitle());
        String message = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.CASE_BLOCKED",
                lcCase.getTitle(), lcCase.getCaseNo(), taskNames);
        String link = com.ses.common.constant.NotificationLinks.lifecycle(lcCase.getId());

        if (lcCase.getApplicantUserId() != null) {
            publishToRecipient(lcCase.getApplicantUserId(), lcCase, "CASE_BLOCKED", title, message, link, dedupeKey);
        } else {
            publishToFallbackRecipients(lcCase, "CASE_BLOCKED", title, message, link, dedupeKey);
        }
    }

    @Override
    public void notifyCaseCompleted(LifecycleCase lcCase) {
        String dedupeKey = String.format("lifecycle-case-completed-%d", lcCase.getId());
        String title = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.CASE_COMPLETED.title", lcCase.getTitle());
        String message = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.CASE_COMPLETED", lcCase.getTitle(), lcCase.getCaseNo());
        String link = com.ses.common.constant.NotificationLinks.lifecycle(lcCase.getId());

        if (lcCase.getApplicantUserId() != null) {
            publishToRecipient(lcCase.getApplicantUserId(), lcCase, "CASE_COMPLETED", title, message, link, dedupeKey);
        } else {
            publishToFallbackRecipients(lcCase, "CASE_COMPLETED", title, message, link, dedupeKey);
        }
    }

    /**
     * 確認待ちの通知は、案件のtenantの有効な確認者（管理者・HR）とタスクの担当者だけへ個別に配信する
     * （W3-21a review P3-7。lifecycle menuの全利用者への配信では範囲外の営業・マネージャーにも案件番号とタスク名が届く）。
     * 案件title（氏名を含み得る）・業務comment・文書titleは載せず、案件番号とタスク名だけを出す。
     * dedupe keyは {@link NotificationService#publishToUser} が宛先ごとに一意化する。
     */
    @Override
    public void notifyDualConfirmationSubmitted(LifecycleTask task, LifecycleCase lcCase, long submissionId,
                                                long submitterUserId) {
        String dedupeKey = String.format("lifecycle-dual-submitted-%d", submissionId);
        String title = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.DUAL_CONFIRMATION_PENDING.title", task.getTaskName());
        String message = com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.DUAL_CONFIRMATION_PENDING",
                lcCase.getCaseNo(), task.getTaskName());
        String link = com.ses.common.constant.NotificationLinks.lifecycle(lcCase.getId());
        Set<Long> recipients = dualConfirmationPendingRecipients(task, lcCase);
        // 提出者本人は自分の提出を確認できない（確認者のroleでも canDecide=false）ため「確認待ち」を送らない（D-3）
        recipients.remove(submitterUserId);
        for (Long recipient : recipients) {
            publishToRecipient(recipient, lcCase, "DUAL_CONFIRMATION_PENDING", title, message, link, dedupeKey);
        }
    }

    /**
     * 確認待ちの宛先: 案件のtenantの有効な管理者・HR（確認者）と、有効なタスクの担当者。tenantが無ければ担当者だけ。
     * 提出者本人は呼出し側（{@link #notifyDualConfirmationSubmitted}）で除く（RB-POSTLAUNCH D-3。以前は呼出しが
     * 提出者IDを持たなかったため除けなかった。review P3-3(b)）。
     */
    private Set<Long> dualConfirmationPendingRecipients(LifecycleTask task, LifecycleCase lcCase) {
        Set<Long> recipients = new LinkedHashSet<>();
        String tenantId = lcCase.getTenantId();
        if (tenantId == null || tenantId.isBlank()) {
            log.warn("[二者確認] 案件のtenantが無いため確認者へ確認待ちを通知できません: caseId={} taskId={}",
                    lcCase.getId(), task.getId());
        } else {
            for (String role : DUAL_CONFIRMER_ROLES) {
                List<SysUser> confirmers = sysUserMapper.selectActiveByRoleAndTenant(role, tenantId.trim());
                if (confirmers != null) {
                    confirmers.stream().filter(Objects::nonNull).map(SysUser::getId).filter(Objects::nonNull)
                            .forEach(recipients::add);
                }
            }
        }
        if (task.getAssigneeUserId() != null && activeUser(task.getAssigneeUserId(), tenantId)) {
            recipients.add(task.getAssigneeUserId());
        }
        return recipients;
    }

    /**
     * 担当者・申請者が解決できない通知のフォールバック宛先（#797）: 案件tenantの
     * 有効な管理者・HR（二者確認の確認者と同じ母集団）。宛先が1人もいなければ
     * 無言で捨てずwarnに残す。
     */
    private void publishToFallbackRecipients(LifecycleCase lcCase, String type, String title,
                                             String message, String link, String dedupeKey) {
        String tenantId = lcCase.getTenantId();
        Set<Long> recipients = new LinkedHashSet<>();
        if (tenantId != null && !tenantId.isBlank()) {
            for (String role : DUAL_CONFIRMER_ROLES) {
                List<SysUser> users = sysUserMapper.selectActiveByRoleAndTenant(role, tenantId.trim());
                if (users != null) {
                    users.stream().filter(Objects::nonNull).map(SysUser::getId)
                            .filter(Objects::nonNull).forEach(recipients::add);
                }
            }
        }
        if (recipients.isEmpty()) {
            log.warn("[ライフサイクル通知] 宛先を解決できないため通知を作成しません: type={} caseId={}",
                    type, lcCase.getId());
            return;
        }
        recipients.forEach(recipient -> publishToRecipient(recipient, lcCase, type, title, message, link, dedupeKey));
    }

    /**
     * #1225: 要員の宛先には管理画面（/lifecycle/{id}・menu=lifecycle。開けず、menuも無いため
     * お知らせ自体が隠れていた）ではなく本人の手続き画面（/my/lifecycle・menu=myLifecycle）で出す。
     * それ以外の宛先は従来どおり管理画面へ。menu_keyは必ず付ける（無いと非管理者から不可視）。
     */
    private void publishToRecipient(Long recipientId, LifecycleCase lcCase, String type, String title,
                                    String message, String link, String dedupeKey) {
        boolean engineer = isEngineer(recipientId, lcCase == null ? null : lcCase.getTenantId());
        notificationService.publishToUser(recipientId, type, title, message,
                engineer ? com.ses.common.constant.NotificationLinks.MY_LIFECYCLE : link, dedupeKey,
                engineer ? "myLifecycle" : "lifecycle");
    }

    private boolean isEngineer(Long userId, String tenantId) {
        if (userId == null) {
            return false;
        }
        SysUser user = tenantId == null || tenantId.isBlank()
                ? sysUserMapper.selectById(userId)
                : sysUserMapper.selectByIdAndTenant(userId, tenantId.trim());
        return user != null && "要員".equals(user.getRole());
    }

    /** 担当者が有効（status=1・未削除。tenantがあればそのtenant内）か（W3-21b review P3-3(a)）。 */
    private boolean activeUser(Long userId, String tenantId) {
        SysUser user = tenantId == null || tenantId.isBlank()
                ? sysUserMapper.selectById(userId)
                : sysUserMapper.selectByIdAndTenant(userId, tenantId.trim());
        return user != null && Integer.valueOf(1).equals(user.getStatus());
    }

    @Override
    public void notifyDualConfirmationDecided(LifecycleTask task, LifecycleCase lcCase, long submissionId,
                                              long submitterUserId, boolean confirmed, boolean selfService) {
        String dedupeKey = String.format("lifecycle-dual-decided-%d", submissionId);
        String title = confirmed
                ? com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.DUAL_CONFIRMATION_CONFIRMED.title", task.getTaskName())
                : com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.DUAL_CONFIRMATION_REJECTED.title", task.getTaskName());
        String message = confirmed
                ? com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.DUAL_CONFIRMATION_CONFIRMED", lcCase.getCaseNo(), task.getTaskName())
                : com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.DUAL_CONFIRMATION_REJECTED", lcCase.getCaseNo(), task.getTaskName());
        String link = selfService ? com.ses.common.constant.NotificationLinks.MY_LIFECYCLE : com.ses.common.constant.NotificationLinks.lifecycle(lcCase.getId());
        // #1225: menu_keyが無いと非管理者から不可視になる。本人画面か管理画面かに合わせて付ける。
        notificationService.publishToUser(submitterUserId, confirmed ? "DUAL_CONFIRMATION_CONFIRMED"
                : "DUAL_CONFIRMATION_REJECTED", title, message, link, dedupeKey,
                selfService ? "myLifecycle" : "lifecycle");
    }
}
