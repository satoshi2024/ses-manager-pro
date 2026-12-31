package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.common.result.ApiResult;
import com.ses.common.util.SecurityUtils;
import com.ses.dto.task.TaskDetailsUpdateRequest;
import com.ses.entity.Notification;
import com.ses.entity.Task;
import com.ses.mapper.NotificationMapper;
import com.ses.service.TaskService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.List;

/**
 * タスク（ToDo） REST API コントローラー
 */
@RestController
@RequestMapping("/api/tasks")
public class TaskApiController {

    @Autowired
    private TaskService taskService;

    @Autowired
    private NotificationMapper notificationMapper;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private org.springframework.context.MessageSource messageSource;

    /**
     * ログインユーザー関連タスク一覧
     */
    @GetMapping
    public ApiResult<List<Task>> getTasks() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "認証が必要です");
        }
        List<Task> tasks = taskService.getTasksForUser(userId);
        return ApiResult.success(tasks);
    }

    @GetMapping("/page")
    public ApiResult<com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.task.TaskListDto>> getTasksPage(
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String priority,
            @RequestParam(required = false) Long assigneeUserId,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) Boolean overdue,
            @RequestParam(required = false) Long current,
            @RequestParam(required = false) Long size) {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "認証が必要です");
        }
        return ApiResult.success(taskService.getTasksPage(status, priority, assigneeUserId, keyword, overdue, current, size, userId));
    }

    /** 1件の取得（通知から開く時。見られる範囲は一覧と同じ。#991） */
    @GetMapping("/{id}")
    public ApiResult<com.ses.dto.task.TaskListDto> getTask(@PathVariable("id") Long taskId) {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "認証が必要です");
        }
        return ApiResult.success(taskService.getTaskForView(taskId, userId));
    }

    /**
     * 期限超過タスク一覧
     */
    @GetMapping("/overdue")
    public ApiResult<List<Task>> getOverdueTasks() {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "認証が必要です");
        }
        List<Task> overdueTasks = taskService.getOverdueTasksForUser(userId, LocalDate.now());
        return ApiResult.success(overdueTasks);
    }

    /**
     * タスク登録
     */
    @PostMapping
    public ApiResult<Task> createTask(@RequestBody Task task) {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "認証が必要です");
        }
        Task created = taskService.createTask(task, userId);
        return ApiResult.success(created);
    }

    /**
     * ステータス更新
     */
    @PutMapping("/{id}/status")
    public ApiResult<Task> updateStatus(
            @PathVariable("id") Long taskId,
            @RequestParam("status") String status) {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "認証が必要です");
        }
        Task updated = taskService.updateStatus(taskId, status, userId);
        return ApiResult.success(updated);
    }

    /**
     * 詳細変更（担当・期限・優先度）
     */
    @PutMapping("/{id}/details")
    public ApiResult<Task> updateDetails(
            @PathVariable("id") Long taskId,
            @RequestBody TaskDetailsUpdateRequest req) {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "認証が必要です");
        }
        if (req == null) {
            throw new BusinessException(400, "リクエストボディが必要です");
        }
        Task updated = taskService.updateTaskDetails(
                taskId,
                req.getTitle(),
                req.getDescription(),
                req.getAssigneeUserId(),
                req.getDueDate(),
                req.getClearDueDate(),
                req.getPriority(),
                req.getVersion(),
                userId);
        return ApiResult.success(updated);
    }

    /**
     * 通知からタスク作成
     */
    @PostMapping("/from-notification/{notificationId}")
    public ApiResult<Task> createTaskFromNotification(
            @PathVariable("notificationId") Long notificationId,
            @RequestParam(name = "dueDate", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate dueDate) {
        Long userId = SecurityUtils.currentUserId();
        if (userId == null) {
            throw new BusinessException(401, "認証が必要です");
        }

        Notification notification = notificationMapper.selectById(notificationId);
        if (notification == null) {
            throw new BusinessException(404, "対象の通知が見つかりません: " + notificationId);
        }
        if (notification.getRecipientUserId() != null && !java.util.Objects.equals(notification.getRecipientUserId(), userId)) {
            String role = SecurityUtils.currentRole();
            if (!"管理者".equals(role)) {
                throw new BusinessException(404, "対象の通知が見つかりません: " + notificationId);
            }
        }

        Task task = new Task();
        // key形式で保存された題名・本文（#1215）はタスクへ写す前に表示言語で解決し、生keyを残さない。
        java.util.Locale locale = org.springframework.context.i18n.LocaleContextHolder.getLocale();
        String resolvedTitle = com.ses.service.notification.NotificationMessageText.resolveTitle(
                notification.getType(), notification.getTitle(), messageSource, locale,
                notification.getTitle());
        String notificationTitle = resolvedTitle != null ? resolvedTitle : "通知関連タスク";
        // t_task.title は VARCHAR(255)。長い通知件名でも変換が入力エラーにならないよう切り詰める（#433）
        task.setTitle(notificationTitle.length() > 255 ? notificationTitle.substring(0, 255) : notificationTitle);
        task.setDescription(com.ses.service.notification.NotificationMessageText.resolve(
                notification.getMessage(), messageSource, locale, notification.getMessage()));
        task.setAssigneeUserId(userId);
        task.setDueDate(dueDate);
        task.setPriority("MEDIUM");

        Task created = taskService.createTask(task, userId);
        return ApiResult.success(created);
    }
}
