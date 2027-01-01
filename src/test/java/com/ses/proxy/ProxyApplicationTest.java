package com.ses.proxy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerAccountLink;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.LeaveLedger;
import com.ses.entity.LeaveRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalDelegationTypeMapper;
import com.ses.mapper.ApprovalParticipantMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EmployeeAttendanceBreakMapper;
import com.ses.mapper.EmployeeAttendanceMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.LeaveLedgerMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.WorkCalendarDayMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalNotificationService;
import com.ses.service.approval.ApprovalRequestCommand;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.attendance.AttendanceCalculator;
import com.ses.service.attendance.AttendanceScopeResolver;
import com.ses.service.attendance.AttendanceScopeSnapshot;
import com.ses.service.attendance.overtime.OvertimeComplianceService;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.expense.impl.ExpenseRequestServiceImpl;
import com.ses.service.impl.ApprovalEngineServiceImpl;
import com.ses.service.impl.AttendanceServiceImpl;
import com.ses.service.impl.LeaveServiceImpl;
import com.ses.service.approval.ResolvedRoute;
import com.ses.service.approval.RouteResolverService;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.epoch.ActorShareLock;
import com.ses.service.security.epoch.OrganizationShareLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1757 代行申請の回帰: 代行申請の成功と履歴（申請者・代行者）、自己承認禁止、
 * 非権限者の拒否、HRの法人scope外拒否を、休暇・経費・勤怠・承認engineで固定する。
 */
class ProxyApplicationTest {

    private static final long OPERATOR_ID = 1L;
    private static final long TARGET_USER_ID = 9L;
    private static final long TARGET_ENGINEER_ID = 20L;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        for (Class<?> entity : List.of(LeaveRequest.class, LeaveLedger.class,
                AttendanceMonth.class, ApprovalRequest.class, ExpenseRequest.class)) {
            if (com.baomidou.mybatisplus.core.metadata.TableInfoHelper.getTableInfo(entity) == null) {
                com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                        new org.apache.ibatis.builder.MapperBuilderAssistant(
                                new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), entity);
            }
        }
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    private void authenticate(long userId, String role) {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(String.valueOf(userId), "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_" + role))));
    }

    // ---------------------------------------------------------------- 休暇

    private LeaveServiceImpl leaveService(LeaveRequestMapper leaveMapper,
                                          ApprovalEngineService engine,
                                          AttendanceScopeResolver scope,
                                          EngineerAccountLinkService link) {
        AttendanceCalculator calculator = mock(AttendanceCalculator.class);
        when(calculator.scheduledMinutesOrNull(any(), any(), any(), any())).thenReturn(480);
        AttendanceMonthMapper months = mock(AttendanceMonthMapper.class);
        when(months.selectList(any())).thenReturn(List.of());
        EngineerMapper engineers = mock(EngineerMapper.class);
        Engineer engineer = new Engineer();
        engineer.setTenantId("default");
        when(engineers.selectByIdForUpdate(TARGET_ENGINEER_ID)).thenReturn(engineer);
        when(engineers.selectById(TARGET_ENGINEER_ID)).thenReturn(engineer);
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getString(eq("leave.balance.source"), any())).thenReturn("external");
        LeaveLedgerMapper ledger = mock(LeaveLedgerMapper.class);
        return new LeaveServiceImpl(leaveMapper, ledger, mock(ApprovalRequestMapper.class),
                months, engineers, link, scope, calculator,
                mock(OrganizationScopeService.class), engine, config,
                mock(OrganizationShareLock.class), mock(ActorShareLock.class),
                mock(MonthlyClosingService.class));
    }

    private LeaveApplyRequest leaveRequest() {
        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setEngineerId(TARGET_ENGINEER_ID);
        request.setLeaveType("有給");
        request.setStartDate(LocalDate.of(2027, 1, 12));
        request.setEndDate(LocalDate.of(2027, 1, 12));
        request.setReason("紙申請の代行入力");
        return request;
    }

    @Test
    void 休暇の代行申請は申請者が対象者で代行者が履歴に残る() {
        authenticate(OPERATOR_ID, "管理者");
        LeaveRequestMapper leaveMapper = mock(LeaveRequestMapper.class);
        when(leaveMapper.selectList(any())).thenReturn(List.of());
        ApprovalEngineService engine = mock(ApprovalEngineService.class);
        ApprovalRequest approval = new ApprovalRequest();
        approval.setId(55L);
        when(engine.request(any())).thenReturn(approval);
        AttendanceScopeResolver scope = mock(AttendanceScopeResolver.class);
        when(scope.requireSnapshot(eq(TARGET_ENGINEER_ID), eq(TARGET_USER_ID), any()))
                .thenReturn(new AttendanceScopeSnapshot(70001L, 30L));
        EngineerAccountLinkService link = mock(EngineerAccountLinkService.class);
        EngineerAccountLink accountLink = new EngineerAccountLink();
        accountLink.setEngineerId(TARGET_ENGINEER_ID);
        accountLink.setSysUserId(TARGET_USER_ID);
        when(link.findByEngineerId(TARGET_ENGINEER_ID)).thenReturn(accountLink);

        leaveService(leaveMapper, engine, scope, link).applyOnBehalf(leaveRequest());

        ArgumentCaptor<LeaveRequest> leaveCaptor = ArgumentCaptor.forClass(LeaveRequest.class);
        verify(leaveMapper).insert(leaveCaptor.capture());
        assertThat(leaveCaptor.getValue().getEngineerId()).isEqualTo(TARGET_ENGINEER_ID);
        assertThat(leaveCaptor.getValue().getProxyUserId()).isEqualTo(OPERATOR_ID);
        ArgumentCaptor<ApprovalRequestCommand> commandCaptor =
                ArgumentCaptor.forClass(ApprovalRequestCommand.class);
        verify(engine).request(commandCaptor.capture());
        assertThat(commandCaptor.getValue().applicantId()).isEqualTo(TARGET_USER_ID);
        assertThat(commandCaptor.getValue().proxyApplicantId()).isEqualTo(OPERATOR_ID);
        assertThat(commandCaptor.getValue().payload())
                .containsEntry("engineerId", TARGET_ENGINEER_ID)
                .containsEntry("proxyApplicantId", OPERATOR_ID);
    }

    @Test
    void 休暇の代行申請はマネージャーにはできない() {
        authenticate(2L, "マネージャー");
        LeaveRequestMapper leaveMapper = mock(LeaveRequestMapper.class);
        LeaveServiceImpl service = leaveService(leaveMapper, mock(ApprovalEngineService.class),
                mock(AttendanceScopeResolver.class), mock(EngineerAccountLinkService.class));

        assertThatThrownBy(() -> service.applyOnBehalf(leaveRequest()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.proxy.roleDenied");
        verify(leaveMapper, never()).insert(any(LeaveRequest.class));
    }

    @Test
    void 休暇の代行申請はHRの担当法人外の要員にはできない() {
        authenticate(3L, "HR");
        AttendanceScopeResolver scope = mock(AttendanceScopeResolver.class);
        when(scope.allowedHrLegalEntityIds(eq(3L), any())).thenReturn(Set.of(70002L));
        when(scope.resolveSnapshot(eq(TARGET_ENGINEER_ID), eq(null), any()))
                .thenReturn(new AttendanceScopeSnapshot(70001L, 30L));
        LeaveRequestMapper leaveMapper = mock(LeaveRequestMapper.class);
        LeaveServiceImpl service = leaveService(leaveMapper, mock(ApprovalEngineService.class),
                scope, mock(EngineerAccountLinkService.class));

        assertThatThrownBy(() -> service.applyOnBehalf(leaveRequest()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(404);
        verify(leaveMapper, never()).insert(any(LeaveRequest.class));
    }

    // ---------------------------------------------------------------- 経費

    private ExpenseRequestServiceImpl expenseService(ExpenseRequestMapper expenseMapper,
                                                     ApprovalTargetAdapterRegistry registry,
                                                     EngineerAccountLinkService link,
                                                     EngineerMapper engineers) {
        Clock clock = Clock.fixed(Instant.parse("2027-01-05T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        return new ExpenseRequestServiceImpl(expenseMapper, engineers,
                mock(ApprovalRequestMapper.class), mock(DocumentVersionMapper.class),
                mock(CustomerMapper.class), mock(ProjectMapper.class),
                mock(DocumentLinkCommandService.class), registry,
                mock(ApprovalEngineService.class), mock(DocumentService.class), link,
                mock(NotificationService.class), mock(OrganizationScopeService.class),
                mock(DataScopeService.class), clock);
    }

    @Test
    void 経費の代行下書きと提出は申請者が対象者で代行者が残る() {
        authenticate(OPERATOR_ID, "管理者");
        ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
        EngineerMapper engineers = mock(EngineerMapper.class);
        when(engineers.selectByIdForTenant(TARGET_ENGINEER_ID, "default"))
                .thenReturn(new Engineer());
        EngineerAccountLinkService link = mock(EngineerAccountLinkService.class);
        ExpenseRequestServiceImpl service = expenseService(expenseMapper,
                mock(ApprovalTargetAdapterRegistry.class), link, engineers);

        service.createDraftOnBehalf(TARGET_ENGINEER_ID,
                new ExpenseRequestService.ExpenseDraftCommand(
                        LocalDate.of(2027, 1, 4), "交通費", new BigDecimal("1200"),
                        null, null, "紙の領収書の代行入力"));

        ArgumentCaptor<ExpenseRequest> captor = ArgumentCaptor.forClass(ExpenseRequest.class);
        verify(expenseMapper).insert(captor.capture());
        assertThat(captor.getValue().getEngineerId()).isEqualTo(TARGET_ENGINEER_ID);
        assertThat(captor.getValue().getProxyUserId()).isEqualTo(OPERATOR_ID);
        assertThat(captor.getValue().getStatus()).isEqualTo("下書き");
    }

    @Test
    void 経費の代行提出は対象者を申請者として承認へ渡す() {
        authenticate(OPERATOR_ID, "HR");
        ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
        ExpenseRequest draft = new ExpenseRequest();
        draft.setId(7L);
        draft.setEngineerId(TARGET_ENGINEER_ID);
        draft.setProxyUserId(OPERATOR_ID);
        draft.setStatus("下書き");
        draft.setCategory("交通費");
        draft.setExpenseDate(LocalDate.of(2027, 1, 4));
        draft.setAmount(new BigDecimal("1200"));
        draft.setReceiptDocumentId(88L);
        draft.setVersion(0);
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(draft);
        when(expenseMapper.update(any(), any())).thenReturn(1);
        ApprovalTargetAdapterRegistry registry = mock(ApprovalTargetAdapterRegistry.class);
        ApprovalRequest approval = new ApprovalRequest();
        approval.setId(99L);
        when(registry.request(any(), any(), any(), any(), any(), any())).thenReturn(approval);
        EngineerAccountLinkService link = mock(EngineerAccountLinkService.class);
        EngineerAccountLink accountLink = new EngineerAccountLink();
        accountLink.setSysUserId(TARGET_USER_ID);
        when(link.findByEngineerId(TARGET_ENGINEER_ID)).thenReturn(accountLink);

        ExpenseRequestService.ExpenseRequestDto dto = expenseService(expenseMapper, registry,
                link, mock(EngineerMapper.class)).submitOnBehalf(7L);

        verify(registry).request(eq("expense.request"), eq("EXPENSE_REQUEST"), eq(7L),
                any(), eq(TARGET_USER_ID), eq(OPERATOR_ID));
        assertThat(dto.proxyUserId()).isEqualTo(OPERATOR_ID);
    }

    @Test
    void 経費の代行下書きは代行者以外が提出できない() {
        authenticate(4L, "管理者");
        ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
        ExpenseRequest draft = new ExpenseRequest();
        draft.setId(7L);
        draft.setEngineerId(TARGET_ENGINEER_ID);
        draft.setProxyUserId(OPERATOR_ID);
        draft.setStatus("下書き");
        draft.setVersion(0);
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(draft);
        ApprovalTargetAdapterRegistry registry = mock(ApprovalTargetAdapterRegistry.class);

        assertThatThrownBy(() -> expenseService(expenseMapper, registry,
                mock(EngineerAccountLinkService.class), mock(EngineerMapper.class))
                .submitOnBehalf(7L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(404);
        verify(registry, never()).request(any(), any(), any(), any(), any(), any());
    }

    @Test
    void 経費の代行申請は営業にはできない() {
        authenticate(5L, "営業");
        ExpenseRequestServiceImpl service = expenseService(mock(ExpenseRequestMapper.class),
                mock(ApprovalTargetAdapterRegistry.class),
                mock(EngineerAccountLinkService.class), mock(EngineerMapper.class));

        assertThatThrownBy(() -> service.createDraftOnBehalf(TARGET_ENGINEER_ID,
                new ExpenseRequestService.ExpenseDraftCommand(
                        LocalDate.of(2027, 1, 4), "交通費", new BigDecimal("1200"),
                        null, null, "代行")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.proxy.roleDenied");
    }

    // ---------------------------------------------------------------- 勤怠

    private AttendanceServiceImpl attendanceService(AttendanceMonthMapper monthMapper,
                                                    EmployeeAttendanceMapper dayMapper) {
        Clock clock = Clock.fixed(Instant.parse("2027-01-05T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        return new AttendanceServiceImpl(monthMapper, dayMapper,
                mock(EmployeeAttendanceBreakMapper.class), mock(EngineerMapper.class),
                mock(EngineerAccountLinkService.class), mock(OrganizationScopeService.class),
                mock(AttendanceCalculator.class), mock(AttendanceScopeResolver.class),
                mock(ApprovalEngineService.class), mock(WorkCalendarDayMapper.class),
                mock(OvertimeComplianceService.class), mock(NotificationService.class), clock);
    }

    private AttendanceMonth monthRow(String status) {
        AttendanceMonth month = new AttendanceMonth();
        month.setId(31L);
        month.setEngineerId(TARGET_ENGINEER_ID);
        month.setLegalEntityId(70001L);
        month.setOrganizationId(30L);
        month.setWorkMonth(LocalDate.of(2026, 12, 1));
        month.setStatus(status);
        month.setVersion(0);
        return month;
    }

    @Test
    void 勤怠の代行提出は代行者を記録し代行者は自己承認できない() {
        authenticate(OPERATOR_ID, "管理者");
        AttendanceMonthMapper monthMapper = mock(AttendanceMonthMapper.class);
        EmployeeAttendanceMapper dayMapper = mock(EmployeeAttendanceMapper.class);
        AttendanceMonth month = monthRow("入力中");
        when(monthMapper.selectOne(any())).thenReturn(month);
        when(dayMapper.selectCount(any())).thenReturn(0L);
        when(monthMapper.update(any(), any())).thenReturn(1);
        AttendanceServiceImpl service = attendanceService(monthMapper, dayMapper);

        service.submitMonthOnBehalf(TARGET_ENGINEER_ID, "2026-12");

        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<AttendanceMonth>>
                captor = ArgumentCaptor.forClass(
                        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(monthMapper).update(any(), captor.capture());
        assertThat(captor.getValue().getParamNameValuePairs().values())
                .contains(OPERATOR_ID);

        // 提出済み（代行提出）の月を代行者本人が承認しようとすると拒否される。
        AttendanceMonth submitted = monthRow("提出済");
        submitted.setSubmittedBy(OPERATOR_ID);
        submitted.setProxySubmittedBy(OPERATOR_ID);
        when(monthMapper.selectOne(any())).thenReturn(submitted);
        assertThatThrownBy(() -> service.approve(TARGET_ENGINEER_ID, "2026-12"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.approval.selfApproveForbidden");
    }

    @Test
    void 勤怠の代行提出はマネージャーにはできない() {
        authenticate(2L, "マネージャー");
        AttendanceServiceImpl service = attendanceService(mock(AttendanceMonthMapper.class),
                mock(EmployeeAttendanceMapper.class));

        assertThatThrownBy(() -> service.submitMonthOnBehalf(TARGET_ENGINEER_ID, "2026-12"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.proxy.roleDenied");
    }

    // ---------------------------------------------------------------- 承認engine

    @Test
    void 代行者は承認候補から外れ自己承認できない() {
        ApprovalRequestMapper requestMapper = mock(ApprovalRequestMapper.class);
        ApprovalActionMapper actionMapper = mock(ApprovalActionMapper.class);
        ApprovalDelegationMapper delegationMapper = mock(ApprovalDelegationMapper.class);
        when(delegationMapper.selectList(any())).thenReturn(List.of());
        ApprovalDelegationTypeMapper delegationTypeMapper = mock(ApprovalDelegationTypeMapper.class);
        when(delegationTypeMapper.selectRequestTypes(any(), any())).thenReturn(List.of());
        SysUserMapper userMapper = mock(SysUserMapper.class);
        for (long id : new long[]{OPERATOR_ID, TARGET_USER_ID, 30L}) {
            SysUser user = new SysUser();
            user.setId(id);
            user.setTenantId("default");
            user.setStatus(1);
            when(userMapper.selectByIdAndTenant(id, "default")).thenReturn(user);
        }
        RouteResolverService routeResolver = mock(RouteResolverService.class);
        // 承認候補に代行者と別の承認者がいるroute
        when(routeResolver.resolve(any(), any(), any(), any(), any(LocalDate.class)))
                .thenReturn(new ResolvedRoute(1L, 1, null,
                        List.of(new RouteStepGroup(1, null, List.of(OPERATOR_ID, 30L)))));
        Map<Long, ApprovalRequest> stored = new java.util.LinkedHashMap<>();
        when(requestMapper.insert(any(ApprovalRequest.class))).thenAnswer(inv -> {
            ApprovalRequest request = inv.getArgument(0);
            request.setId(77L);
            stored.put(77L, request);
            return 1;
        });
        when(requestMapper.update(any(), any())).thenReturn(1);
        when(requestMapper.selectByIdForUpdate(77L)).thenAnswer(inv -> stored.get(77L));
        when(actionMapper.selectList(any())).thenReturn(List.of());
        ApprovalEngineServiceImpl engine = new ApprovalEngineServiceImpl(requestMapper, actionMapper,
                delegationMapper, delegationTypeMapper, mock(ApprovalParticipantMapper.class),
                userMapper, routeResolver, mock(NotificationService.class),
                mock(ApprovalNotificationService.class),
                new ObjectMapper().findAndRegisterModules(), List.of());

        ApprovalRequest created = engine.request(new ApprovalRequestCommand(
                "leave.request", "LEAVE_REQUEST", 5L, 0L, TARGET_USER_ID, 30L, null,
                Map.of("leaveType", "有給"), Map.of(), "proxy-test-1", OPERATOR_ID));

        assertThat(created.getApplicantId()).isEqualTo(TARGET_USER_ID);
        assertThat(created.getProxyApplicantId()).isEqualTo(OPERATOR_ID);
        assertThat(created.getRouteSnapshotJson()).contains("\"approverUserIds\":[30]");
        assertThatThrownBy(() -> engine.approve(77L, OPERATOR_ID, "承認"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.approval.selfApproveForbidden");
        assertThatThrownBy(() -> engine.reject(77L, OPERATOR_ID, "却下"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.approval.selfApproveForbidden");
    }
}
