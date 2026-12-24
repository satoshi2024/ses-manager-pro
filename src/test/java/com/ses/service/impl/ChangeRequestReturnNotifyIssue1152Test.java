package com.ses.service.impl;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.ApprovalAction;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.EngineerChangeRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalParticipantMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.EngineerChangeRequestMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalNotificationService;
import com.ses.service.approval.ApprovalRequestCommand;
import com.ses.service.approval.ApprovalTargetAdapter;
import com.ses.service.approval.ResolvedRoute;
import com.ses.service.approval.RouteResolverService;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.changerequest.EngineerChangeRequestService;
import com.ses.service.changerequest.impl.EngineerChangeRequestServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1152: 変更申請の差戻し・却下で、要員本人へ理由入りのお知らせが届き
 * （承認画面は要員が開けないため myProfile メニュー・/my/profile リンク）、
 * 本人一覧の DTO にも理由が入ること。
 */
@ExtendWith(MockitoExtension.class)
class ChangeRequestReturnNotifyIssue1152Test {

    @Mock ApprovalRequestMapper requestMapper;
    @Mock ApprovalActionMapper actionMapper;
    @Mock ApprovalDelegationMapper delegationMapper;
    @Mock ApprovalDelegationTypeMapper delegationTypeMapper;
    @Mock ApprovalParticipantMapper participantMapper;
    @Mock SysUserMapper userMapper;
    @Mock RouteResolverService routeResolver;
    @Mock NotificationService notificationService;
    @Mock ApprovalNotificationService approvalNotificationService;
    @Mock ApprovalTargetAdapter adapter;

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private final List<ApprovalAction> actions = new ArrayList<>();
    private ApprovalRequest storedRequest;
    private ApprovalEngineServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        SysUser applicant = new SysUser();
        applicant.setId(10L);
        applicant.setTenantId("default");
        applicant.setStatus(1);
        lenient().when(userMapper.selectByIdAndTenant(10L, "default")).thenReturn(applicant);
        lenient().when(adapter.supportedRequestTypes()).thenReturn(Set.of("profile.change"));
        lenient().when(routeResolver.resolve(eq("profile.change"), any(), any(), eq(10L), any(LocalDate.class)))
                .thenReturn(new ResolvedRoute(1L, 1, null, List.of(new RouteStepGroup(1, null, List.of(20L)))));
        lenient().when(requestMapper.selectByIdForUpdate(1L)).thenAnswer(invocation -> storedRequest);
        lenient().when(requestMapper.update(any(), any())).thenReturn(1);
        lenient().doAnswer(invocation -> {
            ApprovalRequest request = invocation.getArgument(0);
            request.setId(1L);
            storedRequest = request;
            return 1;
        }).when(requestMapper).insert(any(ApprovalRequest.class));
        lenient().when(actionMapper.selectList(any())).thenAnswer(invocation -> actions);
        lenient().when(delegationMapper.selectList(any())).thenReturn(List.of());
        lenient().doAnswer(invocation -> {
            ApprovalAction action = invocation.getArgument(0);
            action.setId((long) actions.size() + 1L);
            actions.add(action);
            return 1;
        }).when(actionMapper).insert(any(ApprovalAction.class));

        service = new ApprovalEngineServiceImpl(requestMapper, actionMapper, delegationMapper,
                delegationTypeMapper, participantMapper, userMapper, routeResolver, notificationService,
                approvalNotificationService, objectMapper, List.of(adapter));
    }

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    private ApprovalRequest requestChange() {
        return service.request(new ApprovalRequestCommand(
                "profile.change", "CHANGE_REQUEST", 42L, 1L, 10L, null,
                BigDecimal.ZERO, Map.of("action", "submit"), Map.of(), null));
    }

    @Test
    void 差戻しで本人へ理由入りのお知らせが届く() {
        ApprovalRequest request = requestChange();
        service.returnForRevision(request.getId(), 20L, "最寄駅を直してください");

        verify(notificationService).publishToUser(eq(10L), eq("CHANGE_REQUEST_RETURNED"), any(),
                contains("最寄駅を直してください"), eq("/my/profile"), any(), eq("myProfile"));
    }

    @Test
    void 却下で本人へ理由入りのお知らせが届く() {
        ApprovalRequest request = requestChange();
        service.reject(request.getId(), 20L, "希望単価が高すぎます");

        verify(notificationService).publishToUser(eq(10L), eq("CHANGE_REQUEST_REJECTED"), any(),
                contains("希望単価が高すぎます"), eq("/my/profile"), any(), eq("myProfile"));
    }

    @Test
    void 本人一覧のDTOに差戻し理由が入る() {
        EngineerChangeRequestMapper changeRequestMapper = mock(EngineerChangeRequestMapper.class);
        ApprovalRequestMapper approvalRequestMapper = mock(ApprovalRequestMapper.class);
        ApprovalActionMapper approvalActionMapper = mock(ApprovalActionMapper.class);

        EngineerChangeRequest change = EngineerChangeRequest.builder()
                .engineerId(7L).requestType("profile.change").payloadJson("{}").diffJson("{}")
                .status("申請中").approvalRequestId(99L).version(1).build();
        change.setId(42L);
        Page<EngineerChangeRequest> page = new Page<>(1, 10, 1);
        page.setRecords(List.of(change));
        when(changeRequestMapper.selectPage(any(), any())).thenReturn(page);

        ApprovalRequest approval = new ApprovalRequest();
        approval.setId(99L);
        approval.setStatus("returned");
        when(approvalRequestMapper.selectList(any())).thenReturn(List.of(approval));

        ApprovalAction action = ApprovalAction.builder()
                .tenantId("default").requestId(99L).action("RETURN")
                .comment("最寄駅を直してください").build();
        when(approvalActionMapper.selectList(any())).thenReturn(List.of(action));

        EngineerChangeRequestServiceImpl changeService = new EngineerChangeRequestServiceImpl(
                changeRequestMapper, null, null, null, null, approvalRequestMapper,
                null, null, null, null, null, null, null, null, null, null, null, null, null,
                null, objectMapper, null, null, null, approvalActionMapper);

        EngineerChangeRequestService.ChangeRequestDto dto =
                changeService.pageOwn(7L, null, 1, 10).getRecords().get(0);
        assertEquals("returned", dto.approvalStatus());
        assertEquals("最寄駅を直してください", dto.approvalComment());
    }
}
