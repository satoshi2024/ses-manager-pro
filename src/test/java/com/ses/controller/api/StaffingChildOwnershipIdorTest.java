package com.ses.controller.api;

import com.ses.common.exception.BusinessException;
import com.ses.dto.staffing.AllocationCardDto;
import com.ses.entity.AllocationPlan;
import com.ses.entity.ProjectPosition;
import com.ses.mapper.ProjectPositionMapper;
import com.ses.service.ProjectService;
import com.ses.service.security.DataScopeService;
import com.ses.service.staffing.AllocationPlanService;
import com.ses.service.staffing.PositionService;
import com.ses.service.staffing.StaffingBoardService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1250: 子IDがURL親のものでなければ404（IDOR）。
 * 担当案件／担当要員のURLに担当外のポジション・配置IDを組み合わせても
 * 更新・状態遷移・削除・確定・破棄・変更・下書き上書きができないこと。
 */
@ExtendWith(MockitoExtension.class)
class StaffingChildOwnershipIdorTest {

    @Mock private PositionService positionService;
    @Mock private AllocationPlanService allocationService;
    @Mock private StaffingBoardService boardService;
    @Mock private DataScopeService dataScopeService;
    @Mock private com.ses.service.security.ProjectAccessService projectAccessService;
    @Mock private ProjectService projectService;
    @Mock private ProjectPositionMapper positionMapper;

    private ProjectPositionApiController positionController;
    private AllocationApiController allocationController;

    @BeforeEach
    void setUp() {
        positionController = new ProjectPositionApiController(
                positionService, boardService, projectAccessService, projectService);
        allocationController = new AllocationApiController(
                allocationService, boardService, dataScopeService, positionMapper);
    }

    private ProjectPosition position(long id, long projectId) {
        ProjectPosition p = new ProjectPosition();
        p.setId(id);
        p.setProjectId(projectId);
        return p;
    }

    private AllocationPlan allocation(long id, long engineerId) {
        AllocationPlan a = new AllocationPlan();
        a.setId(id);
        a.setEngineerId(engineerId);
        return a;
    }

    private void assert404(Runnable action) {
        BusinessException e = assertThrows(BusinessException.class, action::run);
        assertEquals(404, e.getCode());
    }

    @Test
    void 他案件のポジションは更新状態遷移削除とも404でサービスを呼ばない() {
        when(positionService.get(1L)).thenReturn(position(1L, 6L));
        assert404(() -> positionController.update(4L, 1L, position(1L, 4L)));
        assert404(() -> positionController.changeStatus(4L, 1L, Map.of("status", "候補選定")));
        assert404(() -> positionController.delete(4L, 1L));
        verify(positionService, never()).update(any());
        verify(positionService, never()).changeStatus(anyLong(), any());
        verify(positionService, never()).delete(anyLong());
    }

    @Test
    void 自案件のポジションは従来どおり操作できる() {
        when(positionService.get(1L)).thenReturn(position(1L, 4L));
        when(positionService.update(any())).thenReturn(position(1L, 4L));
        when(positionService.changeStatus(1L, "候補選定")).thenReturn(position(1L, 4L));
        assertEquals(200, positionController.update(4L, 1L, position(1L, 4L)).getCode());
        assertEquals(200, positionController.changeStatus(4L, 1L, Map.of("status", "候補選定")).getCode());
        assertEquals(200, positionController.delete(4L, 1L).getCode());
        verify(positionService).delete(1L);
    }

    @Test
    void 他要員の配置は確定破棄変更とも404でサービスを呼ばない() {
        when(allocationService.get(3L)).thenReturn(allocation(3L, 24L));
        assert404(() -> allocationController.confirm(7L, 3L));
        assert404(() -> allocationController.discard(7L, 3L));
        assert404(() -> allocationController.revise(7L, 3L, allocation(0L, 7L)));
        verify(allocationService, never()).confirm(anyLong());
        verify(allocationService, never()).discard(anyLong());
        verify(allocationService, never()).revise(anyLong(), any());
    }

    @Test
    void 他要員の下書きはbodyのidでも上書きできない() {
        when(allocationService.get(3L)).thenReturn(allocation(3L, 24L));
        AllocationPlan draft = allocation(3L, 7L);
        assert404(() -> allocationController.saveDraft(7L, draft));
        verify(allocationService, never()).saveDraft(any());
    }

    @Test
    void 自要員の配置は従来どおり操作できる() {
        when(allocationService.get(3L)).thenReturn(allocation(3L, 7L));
        when(allocationService.confirm(3L)).thenReturn(allocation(3L, 7L));
        when(boardService.card(3L)).thenReturn(new AllocationCardDto());
        assertEquals(200, allocationController.confirm(7L, 3L).getCode());
        assertEquals(200, allocationController.discard(7L, 3L).getCode());
        verify(allocationService).discard(3L);
    }
}
