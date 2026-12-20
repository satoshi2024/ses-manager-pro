package com.ses.leave;

import com.ses.common.exception.BusinessException;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.LeaveRequest;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.LeaveLedgerMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.SystemConfigService;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.attendance.AttendanceCalculator;
import com.ses.service.attendance.AttendanceScopeResolver;
import com.ses.service.attendance.AttendanceScopeSnapshot;
import com.ses.service.NotificationService;
import com.ses.service.EngineerSalesService;
import com.ses.service.impl.LeaveServiceImpl;
import com.ses.service.leave.LeaveApprovalAdapter;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.epoch.ActorShareLock;
import com.ses.service.security.epoch.OrganizationShareLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #741 review: 休暇申請の全社締め判定のtenant解決。
 * 要員行tenant優先、NULL（legacy行・論理削除で引けない場合）は認証tenantへ
 * fallback、どちらも無ければfail-closed。要員行tenantが非空なら認証tenantと
 * 不一致でも要員行を正とし、跨tenantへ広げない。
 *
 * <p>統合testではアカウント紐付け照会（要員tenant一致が条件）がNULL tenantの
 * 要員を締め判定より前に弾き、認証tenantもテスト環境で束縛されるため、
 * 解決順そのもの（申請側・承認側とも）はここで単体で固定する。
 * 承認側のfallback成功・締め済み拒否は統合testでも検証する。</p>
 */
class LeaveClosingTenantResolutionTest {

    private static final long USER_ID = 92041L;
    private static final long ENGINEER_ID = 92042L;

    private LeaveRequestMapper leaveRequestMapper;
    private AttendanceMonthMapper attendanceMonthMapper;
    private EngineerMapper engineerMapper;
    private MonthlyClosingService monthlyClosingService;
    private LeaveServiceImpl leaveService;

    @BeforeEach
    void setUp() {
        leaveRequestMapper = mock(LeaveRequestMapper.class);
        attendanceMonthMapper = mock(AttendanceMonthMapper.class);
        engineerMapper = mock(EngineerMapper.class);
        EngineerAccountLinkService linkService = mock(EngineerAccountLinkService.class);
        AttendanceScopeResolver scopeResolver = mock(AttendanceScopeResolver.class);
        AttendanceCalculator calculator = mock(AttendanceCalculator.class);
        ApprovalEngineService approvalEngineService = mock(ApprovalEngineService.class);
        SystemConfigService systemConfigService = mock(SystemConfigService.class);
        monthlyClosingService = mock(MonthlyClosingService.class);
        leaveService = new LeaveServiceImpl(
                leaveRequestMapper,
                mock(LeaveLedgerMapper.class),
                mock(ApprovalRequestMapper.class),
                attendanceMonthMapper,
                engineerMapper,
                linkService,
                scopeResolver,
                calculator,
                mock(OrganizationScopeService.class),
                approvalEngineService,
                systemConfigService,
                mock(OrganizationShareLock.class),
                mock(ActorShareLock.class),
                monthlyClosingService);

        when(linkService.findEngineerIdByUserId(USER_ID)).thenReturn(ENGINEER_ID);
        when(scopeResolver.requireSnapshot(eq(ENGINEER_ID), eq(USER_ID), any(LocalDate.class)))
                .thenReturn(new AttendanceScopeSnapshot(70001L, 20L));
        when(calculator.scheduledMinutesOrNull(any(), any(), any(), any())).thenReturn(480);
        when(attendanceMonthMapper.selectList(any())).thenReturn(List.of());
        when(leaveRequestMapper.selectList(any())).thenReturn(List.of());
        when(systemConfigService.getString(eq("leave.balance.source"), any())).thenReturn("external");
        when(approvalEngineService.request(any())).thenReturn(null);
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        com.ses.service.accounting.AccountingTenantContextHolder.clear();
    }

    private void authenticateWithTenant(String tenantId) {
        UsernamePasswordAuthenticationToken token = new UsernamePasswordAuthenticationToken(
                String.valueOf(USER_ID), "n/a",
                List.of(new SimpleGrantedAuthority("ROLE_要員")));
        if (tenantId != null) {
            token.setDetails(Map.of("tenant_id", tenantId));
        }
        SecurityContextHolder.getContext().setAuthentication(token);
    }

    private void engineerTenant(String tenantId) {
        Engineer engineer = new Engineer();
        engineer.setId(ENGINEER_ID);
        engineer.setTenantId(tenantId);
        when(engineerMapper.selectById(ENGINEER_ID)).thenReturn(engineer);
        when(engineerMapper.selectByIdForUpdate(ENGINEER_ID)).thenReturn(engineer);
    }

    private LeaveApplyRequest request() {
        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setLeaveType("有給");
        request.setStartDate(LocalDate.of(2026, 8, 3));
        request.setEndDate(LocalDate.of(2026, 8, 3));
        return request;
    }

    @Test
    void 要員tenantがNULLなら認証tenantで締め判定する() {
        engineerTenant(null);
        authenticateWithTenant("default");

        leaveService.apply(request());

        verify(monthlyClosingService).assertOpenForUpdate("default", "2026-08");
    }

    @Test
    void 要員行が引けなければ認証tenantで締め判定する() {
        // 論理削除等で selectById が null の場合も同じfallback。
        when(engineerMapper.selectById(ENGINEER_ID)).thenReturn(null);
        Engineer locked = new Engineer();
        locked.setId(ENGINEER_ID);
        when(engineerMapper.selectByIdForUpdate(ENGINEER_ID)).thenReturn(locked);
        authenticateWithTenant("default");

        leaveService.apply(request());

        verify(monthlyClosingService).assertOpenForUpdate("default", "2026-08");
    }

    @Test
    void 要員tenantが非空なら認証tenantと不一致でも要員tenantで判定する() {
        engineerTenant("default");
        authenticateWithTenant("other-tenant");

        leaveService.apply(request());

        verify(monthlyClosingService).assertOpenForUpdate("default", "2026-08");
    }

    @Test
    void 要員tenantも認証tenantも無ければfailClosedで拒否する() {
        engineerTenant(null);
        authenticateWithTenant(null);
        // 締め判定側はtenant空を403で弾く（MonthlyClosingServiceImpl.lockMonth）。
        doThrow(BusinessException.of(403, "TENANT_CONTEXT_REQUIRED"))
                .when(monthlyClosingService).assertOpenForUpdate(isNull(), eq("2026-08"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> leaveService.apply(request()));
        assertEquals(403, e.getCode());
        assertEquals("TENANT_CONTEXT_REQUIRED", e.getMessageKey());
        verify(monthlyClosingService).assertOpenForUpdate(isNull(), eq("2026-08"));
    }

    // ===== 承認側（LeaveApprovalAdapter）の同じ解決順 =====

    private LeaveApprovalAdapter adapterWithEngineerTenant(String engineerTenantId) {
        LeaveRequestMapper adapterLeaveMapper = mock(LeaveRequestMapper.class);
        EngineerMapper adapterEngineerMapper = mock(EngineerMapper.class);
        LeaveRequest leave = LeaveRequest.builder()
                .engineerId(ENGINEER_ID)
                .legalEntityId(70001L)
                .organizationId(20L)
                .leaveType("有給")
                .startDate(LocalDate.of(2026, 8, 3))
                .endDate(LocalDate.of(2026, 8, 3))
                .requestedMinutes(480)
                .status("申請中")
                .version(0)
                .build();
        leave.setId(92043L);
        when(adapterLeaveMapper.selectById(92043L)).thenReturn(leave);
        Engineer engineer = new Engineer();
        engineer.setId(ENGINEER_ID);
        engineer.setTenantId(engineerTenantId);
        when(adapterEngineerMapper.selectById(ENGINEER_ID)).thenReturn(engineer);
        return new LeaveApprovalAdapter(
                adapterLeaveMapper,
                mock(LeaveLedgerMapper.class),
                mock(AttendanceMonthMapper.class),
                adapterEngineerMapper,
                mock(EngineerSalesService.class),
                mock(NotificationService.class),
                mock(SystemConfigService.class),
                mock(AttendanceCalculator.class),
                monthlyClosingService);
    }

    private ApprovalRequest approvalRequest() {
        ApprovalRequest request = new ApprovalRequest();
        request.setRequestType(LeaveApprovalAdapter.REQUEST_TYPE);
        request.setTargetId(92043L);
        request.setTargetVersion(0L);
        return request;
    }

    @Test
    void 承認時に要員tenantがNULLなら認証tenantで締め判定する() {
        authenticateWithTenant("default");
        doThrow(BusinessException.of(400, "error.closing.hardLocked"))
                .when(monthlyClosingService).assertOpenForUpdate("default", "2026-08");

        BusinessException e = assertThrows(BusinessException.class,
                () -> adapterWithEngineerTenant(null).applyApproved(approvalRequest()));
        assertEquals("error.leave.closedMonth", e.getMessageKey());
        verify(monthlyClosingService).assertOpenForUpdate("default", "2026-08");
    }

    @Test
    void 承認時に要員tenantが非空なら認証tenantと不一致でも要員tenantで判定する() {
        authenticateWithTenant("other-tenant");
        doThrow(BusinessException.of(400, "error.closing.hardLocked"))
                .when(monthlyClosingService).assertOpenForUpdate("default", "2026-08");

        BusinessException e = assertThrows(BusinessException.class,
                () -> adapterWithEngineerTenant("default").applyApproved(approvalRequest()));
        assertEquals("error.leave.closedMonth", e.getMessageKey());
        verify(monthlyClosingService).assertOpenForUpdate("default", "2026-08");
    }

    @Test
    void 承認時に要員tenantも認証tenantも無ければfailClosedで拒否する() {
        authenticateWithTenant(null);
        doThrow(BusinessException.of(403, "TENANT_CONTEXT_REQUIRED"))
                .when(monthlyClosingService).assertOpenForUpdate(isNull(), eq("2026-08"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> adapterWithEngineerTenant(null).applyApproved(approvalRequest()));
        assertEquals(403, e.getCode());
        assertEquals("TENANT_CONTEXT_REQUIRED", e.getMessageKey());
        verify(monthlyClosingService).assertOpenForUpdate(isNull(), eq("2026-08"));
    }
}
