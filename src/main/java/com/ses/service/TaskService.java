package com.ses.service;

import com.baomidou.mybatisplus.spring.service.IService;
import com.ses.entity.Task;

import java.time.LocalDate;
import java.util.List;

public interface TaskService extends IService<Task> {

    /**
     * タスクを作成
     */
    Task createTask(Task task, Long requesterUserId);

    /**
     * ステータス変更（CAS/状態機械検証適用）
     */
    Task updateStatus(Long taskId, String newStatus, Long operatorUserId);

    /**
     * 担当者・期限・優先度の変更（clearDueDate=true で期限を明示クリア）
     */
    Task updateTaskDetails(Long taskId, Long newAssigneeUserId, LocalDate newDueDate, Boolean clearDueDate, String newPriority, Long operatorUserId);

    /** 件名・詳細を含む詳細変更（title/description が null の項目は未送信として保持、description 空文字はクリア） */
    Task updateTaskDetails(Long taskId, String newTitle, String newDescription, Long newAssigneeUserId, LocalDate newDueDate, Boolean clearDueDate, String newPriority, Long operatorUserId);

    /**
     * 担当者・期限・優先度の変更
     */
    Task updateTaskDetails(Long taskId, Long newAssigneeUserId, LocalDate newDueDate, String newPriority, Long operatorUserId);

    /**
     * 特定ユーザーが可視なタスク一覧（担当者または依頼者）
     */
    List<Task> getTasksForUser(Long userId);

    /**
     * 期限超過タスク一覧を取得（due_date IS NULL は除外）
     */
    List<Task> getOverdueTasksForUser(Long userId, LocalDate asOfDate);

    /**
     * ページ検索付きタスク一覧を取得（担当者名一括取得・N+1抑止）
     */
    com.baomidou.mybatisplus.extension.plugins.pagination.Page<com.ses.dto.task.TaskListDto> getTasksPage(
            String status, String priority, Long assigneeUserId, String keyword, Boolean overdue,
            Long current, Long size, Long userId);

    /** 1件の表示用の取得。見られる範囲は一覧と同じで、範囲外・削除済みは404（#991）。 */
    com.ses.dto.task.TaskListDto getTaskForView(Long taskId, Long userId);
}
