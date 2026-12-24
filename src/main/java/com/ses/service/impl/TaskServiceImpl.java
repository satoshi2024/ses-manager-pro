package com.ses.service.impl;

import com.ses.common.util.LikeEscape;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.spring.service.impl.ServiceImpl;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.Task;
import com.ses.mapper.TaskMapper;
import com.ses.service.NotificationService;
import com.ses.service.TaskService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class TaskServiceImpl extends ServiceImpl<TaskMapper, Task> implements TaskService {

    private static final String STATUS_NOT_STARTED = "NOT_STARTED";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_COMPLETED = "COMPLETED";
    private static final String STATUS_CANCELLED = "CANCELLED";

    private static final Set<String> TERMINAL_STATUSES = Set.of(STATUS_COMPLETED, STATUS_CANCELLED);

    /** 優先度の許可値。画面の選択肢・バッジ表示と一致させる（#433）。 */
    private static final Set<String> ALLOWED_PRIORITIES = Set.of("HIGH", "MEDIUM", "LOW");

    /** t_task.title は VARCHAR(255)。超過はDBエラー500ではなく入力エラー400にする（#433）。 */
    private static final int TITLE_MAX_LENGTH = 255;

    /** t_task.target_type は VARCHAR(64)。 */
    private static final int TARGET_TYPE_MAX_LENGTH = 64;

    private static String validateTitle(String title) {
        if (!StringUtils.hasText(title)) {
            throw BusinessException.of(400, "error.task.titleRequired");
        }
        String trimmed = title.trim();
        if (trimmed.length() > TITLE_MAX_LENGTH) {
            throw BusinessException.of(400, "error.task.titleTooLong");
        }
        return trimmed;
    }

    private static String validatePriority(String priority) {
        String trimmed = priority == null ? null : priority.trim();
        if (!ALLOWED_PRIORITIES.contains(trimmed)) {
            throw BusinessException.of(400, "error.task.priorityInvalid");
        }
        return trimmed;
    }

    private final ObjectProvider<NotificationService> notificationServiceProvider;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.SysUserMapper sysUserMapper;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Task createTask(Task task, Long requesterUserId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        task.setTitle(validateTitle(task.getTitle()));
        if (task.getAssigneeUserId() == null) {
            throw BusinessException.of(400, "error.task.assigneeRequired");
        }
        assertAssignableUser(task.getAssigneeUserId(), tenantId);
        if (task.getTargetType() != null && task.getTargetType().trim().length() > TARGET_TYPE_MAX_LENGTH) {
            throw BusinessException.of(400, "error.task.targetTypeTooLong");
        }
        task.setRequesterUserId(requesterUserId);
        task.setTenantId(tenantId);
        task.setPriority(StringUtils.hasText(task.getPriority())
                ? validatePriority(task.getPriority()) : "MEDIUM");
        task.setStatus(STATUS_NOT_STARTED);
        task.setCompletedAt(null);
        // サーバー管理項目はクライアント指定を受け付けない（ID指定による衝突500や削除済み偽装を防ぐ）
        task.setId(null);
        task.setVersion(null);
        task.setDeletedFlag(null);
        task.setCreatedAt(null);
        task.setUpdatedAt(null);
        save(task);

        // 新規担当者へ通知
        if (!Objects.equals(task.getAssigneeUserId(), requesterUserId)) {
            // #1230: 題名・本文ともkey形式で保存する。
            sendNotification(task.getAssigneeUserId(), "TASK_ASSIGNED",
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.title.TASK_ASSIGNED"),
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.TASK_ASSIGNED", task.getTitle()),
                    com.ses.common.constant.NotificationLinks.task(task.getId()), "task_created_" + task.getId());
        }
        return task;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Task updateStatus(Long taskId, String newStatus, Long operatorUserId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Task task = getOne(new LambdaQueryWrapper<Task>()
                .eq(Task::getId, taskId).eq(Task::getTenantId, tenantId));
        if (task == null) {
            throw BusinessException.of(404, "error.task.notFound", taskId);
        }
        assertTaskOwnerOrAdmin(task, operatorUserId);

        String currentStatus = task.getStatus();

        // 終端状態からの遷移（再オープン）を禁止
        if (TERMINAL_STATUSES.contains(currentStatus)) {
            throw BusinessException.of(400, "error.task.reopenForbidden");
        }

        // 許可される遷移チェック
        if (STATUS_NOT_STARTED.equals(currentStatus)) {
            if (!STATUS_IN_PROGRESS.equals(newStatus) && !STATUS_CANCELLED.equals(newStatus)) {
                throw BusinessException.of(400, "error.task.transitionFromNotStarted");
            }
        } else if (STATUS_IN_PROGRESS.equals(currentStatus)) {
            if (!STATUS_COMPLETED.equals(newStatus) && !STATUS_CANCELLED.equals(newStatus)) {
                throw BusinessException.of(400, "error.task.transitionFromInProgress");
            }
        }

        task.setStatus(newStatus);
        if (STATUS_COMPLETED.equals(newStatus)) {
            task.setCompletedAt(LocalDateTime.now());
        }

        boolean updated = updateById(task);
        if (!updated) {
            throw BusinessException.of(409, "error.task.updateConflict");
        }

        // R2.4: 完了/ステータス変更時に通知を発行
        if (STATUS_COMPLETED.equals(newStatus)) {
            if (!Objects.equals(task.getRequesterUserId(), operatorUserId)) {
                sendNotification(task.getRequesterUserId(), "TASK_COMPLETED",
                        com.ses.service.notification.NotificationMessageText.keyForm("notification.title.TASK_COMPLETED"),
                        com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.TASK_COMPLETED", task.getTitle()),
                        com.ses.common.constant.NotificationLinks.task(task.getId()), "task_completed_" + task.getId());
            }
        }
        return task;
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Task updateTaskDetails(Long taskId, Long newAssigneeUserId, LocalDate newDueDate, String newPriority, Long operatorUserId) {
        return updateTaskDetails(taskId, newAssigneeUserId, newDueDate, false, newPriority, operatorUserId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Task updateTaskDetails(Long taskId, Long newAssigneeUserId, LocalDate newDueDate, Boolean clearDueDate, String newPriority, Long operatorUserId) {
        return updateTaskDetails(taskId, null, null, newAssigneeUserId, newDueDate, clearDueDate, newPriority, operatorUserId);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public Task updateTaskDetails(Long taskId, String newTitle, String newDescription, Long newAssigneeUserId, LocalDate newDueDate, Boolean clearDueDate, String newPriority, Long operatorUserId) {
        String tenantId = AccountingTenantContextHolder.requireTenantContext();
        Task task = getOne(new LambdaQueryWrapper<Task>()
                .eq(Task::getId, taskId).eq(Task::getTenantId, tenantId));
        if (task == null) {
            throw BusinessException.of(404, "error.task.notFound", taskId);
        }
        assertTaskOwnerOrAdmin(task, operatorUserId);

        if (TERMINAL_STATUSES.contains(task.getStatus())) {
            throw BusinessException.of(400, "error.task.terminalUpdateForbidden");
        }

        if (newTitle != null) {
            task.setTitle(validateTitle(newTitle));
        }
        if (newDescription != null) {
            task.setDescription(newDescription.isBlank() ? null : newDescription.trim());
        }

        Long oldAssignee = task.getAssigneeUserId();
        LocalDate oldDueDate = task.getDueDate();

        if (newAssigneeUserId != null) {
            assertAssignableUser(newAssigneeUserId, tenantId);
            task.setAssigneeUserId(newAssigneeUserId);
        }
        if (Boolean.TRUE.equals(clearDueDate)) {
            task.setDueDate(null);
        } else if (newDueDate != null) {
            task.setDueDate(newDueDate);
        }
        if (StringUtils.hasText(newPriority)) {
            task.setPriority(validatePriority(newPriority));
        }
        boolean updated = updateById(task);
        if (!updated) {
            throw BusinessException.of(409, "error.task.updateConflict");
        }

        // R2.4: 担当者変更通知
        if (newAssigneeUserId != null && !Objects.equals(oldAssignee, newAssigneeUserId)) {
            sendNotification(newAssigneeUserId, "TASK_ASSIGNED",
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.TASK_REASSIGNED.title"),
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.TASK_REASSIGNED", task.getTitle()),
                    com.ses.common.constant.NotificationLinks.task(task.getId()), "task_reassigned_" + task.getId() + "_" + newAssigneeUserId);
        }
        // R2.4: 期限変更通知
        if (!Objects.equals(oldDueDate, task.getDueDate()) && task.getAssigneeUserId() != null) {
            String dueStr = task.getDueDate() != null ? task.getDueDate().toString() : "期限なし";
            // 期限なしも文言keyで保存し、表示時に訳す（dedupeKey用のdueStrは従来どおり）。
            String dueArg = task.getDueDate() != null ? dueStr
                    : "[\"notification.msg.TASK_DUE_CHANGED.noDate\"]";
            sendNotification(task.getAssigneeUserId(), "TASK_DUE_CHANGED",
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.title.TASK_DUE_CHANGED"),
                    com.ses.service.notification.NotificationMessageText.keyForm("notification.msg.TASK_DUE_CHANGED", task.getTitle(), dueArg),
                    com.ses.common.constant.NotificationLinks.task(task.getId()), "task_due_changed_" + task.getId() + "_" + dueStr);
        }

        return task;
    }

    @Override
    public List<Task> getTasksForUser(Long userId) {
        if (userId == null) {
            return List.of();
        }
        LambdaQueryWrapper<Task> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Task::getTenantId, AccountingTenantContextHolder.requireTenantContext())
                .and(w -> w.eq(Task::getAssigneeUserId, userId).or().eq(Task::getRequesterUserId, userId))
                .orderByDesc(Task::getCreatedAt);
        return list(wrapper);
    }

    @Override
    public List<Task> getOverdueTasksForUser(Long userId, LocalDate asOfDate) {
        if (userId == null || asOfDate == null) {
            return List.of();
        }
        LambdaQueryWrapper<Task> wrapper = new LambdaQueryWrapper<>();
        wrapper.eq(Task::getTenantId, AccountingTenantContextHolder.requireTenantContext())
                .eq(Task::getAssigneeUserId, userId)
                .in(Task::getStatus, List.of(STATUS_NOT_STARTED, STATUS_IN_PROGRESS))
                .isNotNull(Task::getDueDate)
                .lt(Task::getDueDate, asOfDate)
                .orderByAsc(Task::getDueDate);
        return list(wrapper);
    }

    /**
     * 担当者は同一tenantの有効ユーザーだけにする（#1173）。
     * 存在しない/無効/他tenantのIDへ割り当てると、通知だけ飛んで誰も完了できないタスクが残る。
     * 要員ロール自体は担当にできる（自分のタスクを /todo で見て完了できるよう開放済み）。
     */
    private void assertAssignableUser(Long assigneeUserId, String tenantId) {
        if (sysUserMapper == null || assigneeUserId == null) {
            return;
        }
        com.ses.entity.SysUser assignee = sysUserMapper.selectById(assigneeUserId);
        if (assignee == null || !Integer.valueOf(1).equals(assignee.getStatus())
                || (assignee.getTenantId() != null && !assignee.getTenantId().equals(tenantId))) {
            throw BusinessException.of(400, "error.task.assigneeInvalid");
        }
    }

    private void assertTaskOwnerOrAdmin(Task task, Long operatorUserId) {
        if (operatorUserId == null) {
            throw BusinessException.of(403, "error.task.operatorInvalid");
        }
        String role = SecurityUtils.currentRole();
        if ("管理者".equals(role)) {
            return;
        }
        boolean isAssignee = Objects.equals(task.getAssigneeUserId(), operatorUserId);
        boolean isRequester = Objects.equals(task.getRequesterUserId(), operatorUserId);
        if (!isAssignee && !isRequester) {
            throw BusinessException.of(404, "error.task.notFound", task.getId());
        }
    }

    private void sendNotification(Long userId, String type, String title, String message, String linkUrl, String dedupeKey) {
        if (notificationServiceProvider == null) return;
        NotificationService ns = notificationServiceProvider.getIfAvailable();
        if (ns != null && userId != null) {
            try {
                ns.publishToUser(userId, type, title, message, linkUrl, dedupeKey);
            } catch (Exception e) {
                // 通知失敗が本体更新処理を直接失敗させない
            }
        }
    }

    @Override
    public com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.task.TaskListDto> getTasksPage(
            String status, String priority, Long assigneeUserId, String keyword, Boolean overdue,
            Long current, Long size, Long userId) {
        return tasksPage(null, status, priority, assigneeUserId, keyword, overdue, current, size, userId);
    }

    @Override
    public com.ses.dto.task.TaskListDto getTaskForView(Long taskId, Long userId) {
        return tasksPage(taskId, null, null, null, null, null, 1L, 1L, userId).getRecords().stream().findFirst()
                .orElseThrow(() -> BusinessException.of(404, "error.task.notFound", taskId));
    }

    private com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.task.TaskListDto> tasksPage(
            Long taskId, String status, String priority, Long assigneeUserId, String keyword, Boolean overdue,
            Long current, Long size, Long userId) {
        LambdaQueryWrapper<Task> query = new LambdaQueryWrapper<>();
        query.eq(taskId != null, Task::getId, taskId);
        query.eq(Task::getTenantId, AccountingTenantContextHolder.requireTenantContext());
        String role = SecurityUtils.currentRole();
        if (!"管理者".equals(role)) {
            query.and(q -> q.eq(Task::getAssigneeUserId, userId).or().eq(Task::getRequesterUserId, userId));
        }

        if (StringUtils.hasText(status)) {
            query.eq(Task::getStatus, status);
        }
        if (StringUtils.hasText(priority)) {
            query.eq(Task::getPriority, priority);
        }
        if (assigneeUserId != null) {
            query.eq(Task::getAssigneeUserId, assigneeUserId);
        }
        if (StringUtils.hasText(keyword)) {
            String kw = keyword.trim();
            query.and(q -> q.like(Task::getTitle, LikeEscape.escape(kw)).or().like(Task::getDescription, LikeEscape.escape(kw)));
        }
        if (Boolean.TRUE.equals(overdue)) {
            query.isNotNull(Task::getDueDate).lt(Task::getDueDate, LocalDate.now())
                 .notIn(Task::getStatus, TERMINAL_STATUSES);
        }

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<Task> pageReq =
                com.ses.common.util.PageUtils.safePage(current == null ? 1L : current, size == null ? 20L : size, 100L);
        query.orderByDesc(Task::getId);

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<Task> taskPage = baseMapper.selectPage(pageReq, query);
        List<Task> records = taskPage.getRecords();

        java.util.Set<Long> userIds = records.stream()
                .map(Task::getAssigneeUserId)
                .filter(Objects::nonNull)
                .collect(java.util.stream.Collectors.toSet());
        records.stream().map(Task::getRequesterUserId).filter(Objects::nonNull).forEach(userIds::add);

        java.util.Map<Long, String> userNameMap = (userIds.isEmpty() || sysUserMapper == null) ? java.util.Map.of() :
                sysUserMapper.selectBatchIds(userIds).stream()
                        .collect(java.util.stream.Collectors.toMap(com.ses.entity.SysUser::getId, com.ses.entity.SysUser::getRealName, (a, b) -> a));

        LocalDate today = LocalDate.now();
        List<com.ses.dto.task.TaskListDto> dtos = records.stream().map(t -> {
            boolean isOverdue = t.getDueDate() != null && t.getDueDate().isBefore(today) && !TERMINAL_STATUSES.contains(t.getStatus());
            return com.ses.dto.task.TaskListDto.builder()
                    .id(t.getId())
                    .title(t.getTitle())
                    .description(t.getDescription())
                    .status(t.getStatus())
                    .priority(t.getPriority())
                    .dueDate(t.getDueDate())
                    .assigneeUserId(t.getAssigneeUserId())
                    .assigneeUserName(userNameMap.getOrDefault(t.getAssigneeUserId(), "-"))
                    .createdBy(t.getRequesterUserId())
                    .createdAt(t.getCreatedAt())
                    .updatedAt(t.getUpdatedAt())
                    .overdue(isOverdue)
                    .build();
        }).collect(java.util.stream.Collectors.toList());

        com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.task.TaskListDto> dtoPage =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(taskPage.getCurrent(), taskPage.getSize(), taskPage.getTotal());
        dtoPage.setRecords(dtos);
        return dtoPage;
    }
}
