package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Task;
import com.ses.service.TaskService;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@EnableDefaultTenantTestContext
public class TaskServiceH2Test {

    @Autowired
    private TaskService taskService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /** #1173: 担当者は同一tenantの有効ユーザーだけにできるため、実在する利用者をfixtureにする。 */
    private Long assigneeUserId;

    @BeforeEach
    void setUp() {
        String username = "task-assignee-" + System.nanoTime();
        jdbcTemplate.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, deleted_flag) "
                + "VALUES ('default', ?, 'x', 'タスク担当者', '営業', 1, 0)", username);
        assigneeUserId = jdbcTemplate.queryForObject(
                "SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }

    @Test
    void testTaskLifecycleAndTransitions() {
        // 1. 作成
        Task task = new Task();
        task.setTitle("詳細設計レビュー");
        task.setAssigneeUserId(assigneeUserId);
        task.setPriority("HIGH");
        task.setDueDate(LocalDate.now().plusDays(2));

        Task created = taskService.createTask(task, 1L);
        assertNotNull(created.getId());
        assertEquals("NOT_STARTED", created.getStatus());

        // 2. 未着手 -> 進行中
        Task inProgress = taskService.updateStatus(created.getId(), "IN_PROGRESS", assigneeUserId);
        assertEquals("IN_PROGRESS", inProgress.getStatus());
        assertNull(inProgress.getCompletedAt());

        // 3. 進行中 -> 完了
        Task completed = taskService.updateStatus(created.getId(), "COMPLETED", assigneeUserId);
        assertEquals("COMPLETED", completed.getStatus());
        assertNotNull(completed.getCompletedAt());

        // 4. 終端（COMPLETED）からの再オープン試行は例外
        assertThrows(BusinessException.class, () -> taskService.updateStatus(created.getId(), "IN_PROGRESS", assigneeUserId));
    }

    @Test
    void testDueDateNullExcludedFromOverdue() {
        LocalDate today = LocalDate.now();

        // 期限なしタスク（due_date IS NULL）
        Task nullDateTask = new Task();
        nullDateTask.setTitle("期限なしタスク");
        nullDateTask.setAssigneeUserId(assigneeUserId);
        nullDateTask.setDueDate(null);
        taskService.createTask(nullDateTask, 1L);

        // 期限切れタスク（due_date < today）
        Task overdueTask = new Task();
        overdueTask.setTitle("期限切れタスク");
        overdueTask.setAssigneeUserId(assigneeUserId);
        overdueTask.setDueDate(today.minusDays(1));
        taskService.createTask(overdueTask, 1L);

        // 期限内タスク（due_date >= today）
        Task futureTask = new Task();
        futureTask.setTitle("未来期限タスク");
        futureTask.setAssigneeUserId(assigneeUserId);
        futureTask.setDueDate(today.plusDays(1));
        taskService.createTask(futureTask, 1L);

        List<Task> overdueList = taskService.getOverdueTasksForUser(assigneeUserId, today);
        assertEquals(1, overdueList.size());
        assertEquals("期限切れタスク", overdueList.get(0).getTitle());
    }

    @Test
    void testUpdateDetails_titleAndDescriptionSaved_blankTitleRejected() {
        Task task = new Task();
        task.setTitle("QA3-タスク");
        task.setDescription("QA3説明");
        task.setAssigneeUserId(assigneeUserId);
        Task created = taskService.createTask(task, 1L);

        Task updated = taskService.updateTaskDetails(created.getId(), "QA3-タスク変更後", "QA3説明変更後",
                null, null, null, "HIGH", taskService.getById(created.getId()).getVersion(), 1L);
        assertEquals("QA3-タスク変更後", updated.getTitle());
        assertEquals("QA3説明変更後", updated.getDescription());
        assertEquals("QA3-タスク変更後", taskService.getById(created.getId()).getTitle());

        // 未送信（null）は保持、詳細の空文字はクリア
        Task kept = taskService.updateTaskDetails(created.getId(), null, "", null, null, null, null,
                taskService.getById(created.getId()).getVersion(), 1L);
        assertEquals("QA3-タスク変更後", kept.getTitle());
        assertNull(taskService.getById(created.getId()).getDescription());

        assertThrows(BusinessException.class, () ->
                taskService.updateTaskDetails(created.getId(), "  ", null, null, null, null, null,
                        taskService.getById(created.getId()).getVersion(), 1L));
    }
}
