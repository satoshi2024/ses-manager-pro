package com.ses.service.impl;

import com.ses.common.exception.BusinessException;
import com.ses.entity.Task;
import com.ses.mapper.TaskMapper;
import com.ses.test.EnableDefaultTenantTestContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(MockitoExtension.class)
class TaskServiceImplTest {

    @Mock
    private TaskMapper taskMapper;

    @InjectMocks
    private TaskServiceImpl taskService;

    @BeforeEach
    void setUp() {
        // Set baseMapper for MyBatis-Plus ServiceImpl
        ReflectionTestUtils.setField(taskService, "baseMapper", taskMapper);
    }

    @Test
    @EnableDefaultTenantTestContext
    void createTask_validInput_success() {
        Task task = new Task();
        task.setTitle("新規タスク");
        task.setAssigneeUserId(100L);

        Task created = taskService.createTask(task, 200L);
        assertNotNull(created);
        assertEquals("NOT_STARTED", created.getStatus());
        assertEquals("MEDIUM", created.getPriority());
        assertEquals(200L, created.getRequesterUserId());
    }

    @Test
    @EnableDefaultTenantTestContext
    void createTask_missingTitle_throwsException() {
        Task task = new Task();
        task.setAssigneeUserId(100L);

        BusinessException e = assertThrows(BusinessException.class, () -> taskService.createTask(task, 200L));
        assertEquals(400, e.getCode());
        assertEquals("error.task.titleRequired", e.getMessageKey());
    }

    /** #433: 件名256文字以上はDBエラー500ではなく入力エラー400にする。 */
    @Test
    @EnableDefaultTenantTestContext
    void createTask_titleTooLong_throws400() {
        Task task = new Task();
        task.setTitle("あ".repeat(256));
        task.setAssigneeUserId(100L);

        BusinessException e = assertThrows(BusinessException.class, () -> taskService.createTask(task, 200L));
        assertEquals(400, e.getCode());
        assertEquals("error.task.titleTooLong", e.getMessageKey());
    }

    @Test
    @EnableDefaultTenantTestContext
    void createTask_titleExactly255_success() {
        Task task = new Task();
        task.setTitle("あ".repeat(255));
        task.setAssigneeUserId(100L);
        task.setPriority("HIGH");

        Task created = taskService.createTask(task, 200L);
        assertEquals(255, created.getTitle().length());
        assertEquals("HIGH", created.getPriority());
    }

    /** #433: 不正な優先度は保存されず入力エラー400になる。 */
    @Test
    @EnableDefaultTenantTestContext
    void createTask_invalidPriority_throws400() {
        Task task = new Task();
        task.setTitle("新規タスク");
        task.setAssigneeUserId(100L);
        task.setPriority("INVALID_PRIO");

        BusinessException e = assertThrows(BusinessException.class, () -> taskService.createTask(task, 200L));
        assertEquals(400, e.getCode());
        assertEquals("error.task.priorityInvalid", e.getMessageKey());
    }

    @Test
    @EnableDefaultTenantTestContext
    void createTask_missingAssignee_throwsMessageKey() {
        Task task = new Task();
        task.setTitle("新規タスク");

        BusinessException e = assertThrows(BusinessException.class, () -> taskService.createTask(task, 200L));
        assertEquals(400, e.getCode());
        assertEquals("error.task.assigneeRequired", e.getMessageKey());
    }

    /** #433 横扫: 詳細変更経路でも不正な優先度を拒否する。 */
    @Test
    @EnableDefaultTenantTestContext
    void updateTaskDetails_invalidPriority_throws400() {
        Task existing = new Task();
        existing.setId(1L);
        existing.setTitle("既存タスク");
        existing.setAssigneeUserId(100L);
        existing.setRequesterUserId(100L);
        existing.setStatus("NOT_STARTED");
        existing.setPriority("MEDIUM");
        org.mockito.Mockito.lenient().when(taskMapper.selectOne(org.mockito.ArgumentMatchers.any()))
                .thenReturn(existing);
        org.mockito.Mockito.lenient().when(taskMapper.selectList(org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.List.of(existing));
        org.mockito.Mockito.lenient().when(taskMapper.selectOne(
                        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyBoolean()))
                .thenReturn(existing);

        BusinessException e = assertThrows(BusinessException.class, () ->
                taskService.updateTaskDetails(1L, null, null, null, null, false, "INVALID_PRIO", 100L));
        assertEquals(400, e.getCode());
        assertEquals("error.task.priorityInvalid", e.getMessageKey());
        assertEquals("MEDIUM", existing.getPriority());
    }
}
