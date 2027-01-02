package com.ses.proxy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.entity.ApprovalAction;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.Engineer;
import com.ses.entity.EmployeeAttendance;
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
import static org.mockito.Mockito.inOrder;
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

    // helperが作るmockへの参照（lock順序・engine委譲の検証用）。
    private ActorShareLock lastActorShareLock;
    private ApprovalRequestMapper lastLeaveApprovalMapper;
    private ApprovalRequestMapper lastExpenseApprovalMapper;
    private ApprovalEngineService lastExpenseEngine;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        for (Class<?> entity : List.of(LeaveRequest.class, LeaveLedger.class,
                AttendanceMonth.class, ApprovalRequest.class, ExpenseRequest.class,
                EmployeeAttendance.class)) {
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
        lastLeaveApprovalMapper = mock(ApprovalRequestMapper.class);
        lastActorShareLock = mock(ActorShareLock.class);
        return new LeaveServiceImpl(leaveMapper, ledger, lastLeaveApprovalMapper,
                months, engineers, link, scope, calculator,
                mock(OrganizationScopeService.class), engine, config,
                mock(OrganizationShareLock.class), lastActorShareLock,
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
        lastExpenseApprovalMapper = mock(ApprovalRequestMapper.class);
        lastExpenseEngine = mock(ApprovalEngineService.class);
        return new ExpenseRequestServiceImpl(expenseMapper, engineers,
                lastExpenseApprovalMapper, mock(DocumentVersionMapper.class),
                mock(CustomerMapper.class), mock(ProjectMapper.class),
                mock(DocumentLinkCommandService.class), registry,
                lastExpenseEngine, mock(DocumentService.class), link,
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
                .isEqualTo(403);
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

    // ---------------------------------------------------------------- PR #1785 review B組

    @Test
    void 休暇の代行申請は操作者と対象者の利用者行をid順に先にlockする() {
        // 操作者(10) > 対象者(9) でも id 順（9 → 10）でlockする（高1-3）。
        authenticate(10L, "管理者");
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

        org.mockito.InOrder order = inOrder(lastActorShareLock);
        order.verify(lastActorShareLock).lockActive(TARGET_USER_ID, null);
        order.verify(lastActorShareLock).lockActive(10L, null);
        order.verifyNoMoreInteractions();
    }

    private LeaveRequest returnedLeave() {
        LeaveRequest leave = new LeaveRequest();
        leave.setId(5L);
        leave.setEngineerId(TARGET_ENGINEER_ID);
        leave.setLegalEntityId(70001L);
        leave.setOrganizationId(30L);
        leave.setLeaveType("有給");
        leave.setStartDate(LocalDate.of(2027, 1, 12));
        leave.setEndDate(LocalDate.of(2027, 1, 12));
        leave.setRequestedMinutes(480);
        leave.setStatus("申請中");
        leave.setApprovalRequestId(55L);
        leave.setProxyUserId(OPERATOR_ID);
        leave.setVersion(0);
        return leave;
    }

    private LeaveServiceImpl leaveServiceForReturned(LeaveRequestMapper leaveMapper,
                                                     ApprovalEngineService engine,
                                                     String approvalStatus) {
        AttendanceScopeResolver scope = mock(AttendanceScopeResolver.class);
        when(scope.requireSnapshot(eq(TARGET_ENGINEER_ID), eq(TARGET_USER_ID), any()))
                .thenReturn(new AttendanceScopeSnapshot(70001L, 30L));
        EngineerAccountLinkService link = mock(EngineerAccountLinkService.class);
        EngineerAccountLink accountLink = new EngineerAccountLink();
        accountLink.setEngineerId(TARGET_ENGINEER_ID);
        accountLink.setSysUserId(TARGET_USER_ID);
        when(link.findByEngineerId(TARGET_ENGINEER_ID)).thenReturn(accountLink);
        LeaveServiceImpl service = leaveService(leaveMapper, engine, scope, link);
        ApprovalRequest approval = new ApprovalRequest();
        approval.setId(55L);
        approval.setApplicantId(TARGET_USER_ID);
        approval.setProxyApplicantId(OPERATOR_ID);
        approval.setStatus(approvalStatus);
        when(lastLeaveApprovalMapper.selectByIdAndTenant(55L, "default")).thenReturn(approval);
        return service;
    }

    @Test
    void 代行者は休暇を修正して再提出と取下げができ操作者がengineへ渡る() {
        authenticate(OPERATOR_ID, "管理者");
        LeaveRequestMapper leaveMapper = mock(LeaveRequestMapper.class);
        when(leaveMapper.selectById(5L)).thenReturn(returnedLeave());
        when(leaveMapper.selectList(any())).thenReturn(List.of());
        when(leaveMapper.update(any(), any())).thenReturn(1);
        ApprovalEngineService engine = mock(ApprovalEngineService.class);
        LeaveServiceImpl service = leaveServiceForReturned(leaveMapper, engine, "returned");

        LeaveApplyRequest edit = leaveRequest();
        edit.setStartDate(LocalDate.of(2027, 1, 13));
        edit.setEndDate(LocalDate.of(2027, 1, 13));
        edit.setReason("差戻し修正");
        service.updateReturned(5L, edit);
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper<LeaveRequest>>
                captor = ArgumentCaptor.forClass(
                        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(leaveMapper).update(any(), captor.capture());
        assertThat(captor.getValue().getParamNameValuePairs().values())
                .contains(LocalDate.of(2027, 1, 13), 1);

        service.resubmit(5L);
        verify(engine).resubmit(eq(55L), eq(OPERATOR_ID), any(), any(), any());

        // 取下げは審査中から。approvalのstatusを差し替えて同じserviceで確認する。
        ApprovalRequest inReview = new ApprovalRequest();
        inReview.setId(55L);
        inReview.setApplicantId(TARGET_USER_ID);
        inReview.setProxyApplicantId(OPERATOR_ID);
        inReview.setStatus("in_review");
        when(lastLeaveApprovalMapper.selectByIdAndTenant(55L, "default")).thenReturn(inReview);
        service.withdraw(5L, "予定変更");
        verify(engine).withdraw(55L, OPERATOR_ID, "予定変更");
    }

    @Test
    void 第三者は休暇を修正も再提出も取下げもできない() {
        authenticate(4L, "管理者");
        LeaveRequestMapper leaveMapper = mock(LeaveRequestMapper.class);
        when(leaveMapper.selectById(5L)).thenReturn(returnedLeave());
        ApprovalEngineService engine = mock(ApprovalEngineService.class);
        LeaveServiceImpl service = leaveServiceForReturned(leaveMapper, engine, "returned");
        // 他人の申請の番号は、無い番号と同じ404にする（#1871）。

        assertThatThrownBy(() -> service.updateReturned(5L, leaveRequest()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        assertThatThrownBy(() -> service.resubmit(5L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        assertThatThrownBy(() -> service.withdraw(5L, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(404);
        verify(leaveMapper, never()).update(any(), any());
        verify(engine, never()).resubmit(any(), any(), any(), any(), any());
        verify(engine, never()).withdraw(any(), any(), any());
    }

    private ExpenseRequest proxyExpense() {
        ExpenseRequest expense = new ExpenseRequest();
        expense.setId(7L);
        expense.setEngineerId(TARGET_ENGINEER_ID);
        expense.setProxyUserId(OPERATOR_ID);
        expense.setStatus("申請中");
        expense.setCategory("交通費");
        expense.setExpenseDate(LocalDate.of(2027, 1, 4));
        expense.setAmount(new BigDecimal("1200"));
        expense.setReceiptDocumentId(88L);
        expense.setApprovalRequestId(99L);
        expense.setVersion(1);
        return expense;
    }

    private ExpenseRequestServiceImpl expenseServiceForProxy(ExpenseRequestMapper expenseMapper,
                                                             String approvalStatus) {
        ExpenseRequestServiceImpl service = expenseService(expenseMapper,
                mock(ApprovalTargetAdapterRegistry.class),
                mock(EngineerAccountLinkService.class), mock(EngineerMapper.class));
        ApprovalRequest approval = new ApprovalRequest();
        approval.setId(99L);
        approval.setApplicantId(TARGET_USER_ID);
        approval.setProxyApplicantId(OPERATOR_ID);
        approval.setStatus(approvalStatus);
        when(lastExpenseApprovalMapper.selectByIdAndTenant(99L, "default")).thenReturn(approval);
        return service;
    }

    @Test
    void 代行者は経費を修正して再申請と取下げができ操作者がengineへ渡る() {
        authenticate(OPERATOR_ID, "HR");
        ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(proxyExpense());
        when(expenseMapper.update(any(), any())).thenReturn(1);
        ExpenseRequestServiceImpl service = expenseServiceForProxy(expenseMapper, "returned");

        service.updateDraftOnBehalf(7L, TARGET_ENGINEER_ID, new ExpenseRequestService.ExpenseDraftCommand(
                LocalDate.of(2027, 1, 4), "交通費", new BigDecimal("1500"),
                null, null, "差戻し修正"));
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<ExpenseRequest>>
                captor = ArgumentCaptor.forClass(
                        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class);
        verify(expenseMapper).update(any(), captor.capture());
        assertThat(captor.getValue().getParamNameValuePairs().values())
                .contains(new BigDecimal("1500"));

        service.resubmitOnBehalf(7L);
        verify(lastExpenseEngine).resubmit(99L, OPERATOR_ID, null, null, null);

        ApprovalRequest inReview = new ApprovalRequest();
        inReview.setId(99L);
        inReview.setApplicantId(TARGET_USER_ID);
        inReview.setProxyApplicantId(OPERATOR_ID);
        inReview.setStatus("in_review");
        when(lastExpenseApprovalMapper.selectByIdAndTenant(99L, "default")).thenReturn(inReview);
        service.withdrawOnBehalf(7L, "取消");
        verify(lastExpenseEngine).withdraw(99L, OPERATOR_ID, "取消");
    }

    @Test
    void 第三者は経費を修正も再申請も取下げもできない() {
        authenticate(4L, "管理者");
        ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(proxyExpense());
        ExpenseRequestServiceImpl service = expenseServiceForProxy(expenseMapper, "returned");

        // 代行者本人以外（第三者）は403（requireProxyOwned）。
        assertThatThrownBy(() -> service.updateDraftOnBehalf(7L, TARGET_ENGINEER_ID,
                new ExpenseRequestService.ExpenseDraftCommand(
                        LocalDate.of(2027, 1, 4), "交通費", new BigDecimal("1500"),
                        null, null, "第三者")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);
        assertThatThrownBy(() -> service.resubmitOnBehalf(7L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);
        assertThatThrownBy(() -> service.withdrawOnBehalf(7L, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);
        verify(expenseMapper, never()).update(any(), any());
        verify(lastExpenseEngine, never()).resubmit(any(), any(), any(), any(), any());
        verify(lastExpenseEngine, never()).withdraw(any(), any(), any());
    }

    @Test
    void 代行で日次入力した人は別の人が提出しても勤怠を承認できない() {
        authenticate(OPERATOR_ID, "管理者");
        AttendanceMonthMapper monthMapper = mock(AttendanceMonthMapper.class);
        EmployeeAttendanceMapper dayMapper = mock(EmployeeAttendanceMapper.class);
        AttendanceMonth submitted = monthRow("提出済");
        // 提出者は別人（8）で代行提出でもない。代行日次入力だけが操作者（1）。
        submitted.setSubmittedBy(8L);
        submitted.setProxySubmittedBy(null);
        when(monthMapper.selectOne(any())).thenReturn(submitted);
        when(monthMapper.update(any(), any())).thenReturn(1);
        when(dayMapper.selectCount(any())).thenAnswer(inv -> {
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<?> query =
                    inv.getArgument(0);
            query.getSqlSegment();
            return query.getParamNameValuePairs().values().contains(OPERATOR_ID) ? 1L : 0L;
        });
        AttendanceServiceImpl service = attendanceService(monthMapper, dayMapper);

        assertThatThrownBy(() -> service.approve(TARGET_ENGINEER_ID, "2026-12"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.approval.selfApproveForbidden");

        // 代行入力していない別の管理者は承認できる。
        authenticate(2L, "管理者");
        service.approve(TARGET_ENGINEER_ID, "2026-12");
        verify(monthMapper).update(any(), any());
    }

    private record EngineFixture(ApprovalEngineServiceImpl engine,
                                 ApprovalRequestMapper requestMapper,
                                 ApprovalActionMapper actionMapper,
                                 RouteResolverService routeResolver) {
    }

    private EngineFixture engineFixture(int applicantStatus) {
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
            user.setStatus(id == TARGET_USER_ID ? applicantStatus : 1);
            when(userMapper.selectByIdAndTenant(id, "default")).thenReturn(user);
        }
        RouteResolverService routeResolver = mock(RouteResolverService.class);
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
        // CAS updateのset statusを保存済みentityへ反映し、DBの状態遷移を模す。
        when(requestMapper.update(any(), any())).thenAnswer(inv -> {
            com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<?> wrapper =
                    inv.getArgument(1);
            wrapper.getSqlSegment();
            wrapper.getSqlSet();
            String newStatus = null;
            for (Object value : wrapper.getParamNameValuePairs().values()) {
                if (value instanceof String text && java.util.Set.of(
                        "in_review", "returned", "withdrawn", "approved", "rejected")
                        .contains(text)) {
                    newStatus = text;
                }
            }
            ApprovalRequest current = stored.get(77L);
            if (current != null && newStatus != null) {
                current.setStatus(newStatus);
            }
            return 1;
        });
        when(requestMapper.selectByIdForUpdate(77L)).thenAnswer(inv -> stored.get(77L));
        when(actionMapper.selectList(any())).thenReturn(List.of());
        when(actionMapper.insert(any(ApprovalAction.class))).thenReturn(1);
        ApprovalEngineServiceImpl engine = new ApprovalEngineServiceImpl(requestMapper, actionMapper,
                delegationMapper, delegationTypeMapper, mock(ApprovalParticipantMapper.class),
                userMapper, routeResolver, mock(NotificationService.class),
                mock(ApprovalNotificationService.class),
                new ObjectMapper().findAndRegisterModules(), List.of());
        return new EngineFixture(engine, requestMapper, actionMapper, routeResolver);
    }

    private ApprovalRequest createProxyApproval(EngineFixture fixture) {
        return fixture.engine().request(new ApprovalRequestCommand(
                "leave.request", "LEAVE_REQUEST", 5L, 0L, TARGET_USER_ID, 30L, null,
                Map.of("leaveType", "有給"), Map.of(), "proxy-test-" + System.nanoTime(),
                OPERATOR_ID));
    }

    @Test
    void 代行者はengineで取り下げでき履歴に代行者が残り第三者は403() {
        EngineFixture fixture = engineFixture(1);
        ApprovalRequest created = createProxyApproval(fixture);

        assertThatThrownBy(() -> fixture.engine().withdraw(created.getId(), 99L, "第三者"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);

        fixture.engine().withdraw(created.getId(), OPERATOR_ID, "代行取下げ");
        // 状態遷移はCAS updateでDBへ書かれる（mockではentityへ反映されないため呼出しで確認）。
        verify(fixture.requestMapper(), org.mockito.Mockito.atLeastOnce()).update(any(), any());
        ArgumentCaptor<ApprovalAction> captor = ArgumentCaptor.forClass(ApprovalAction.class);
        verify(fixture.actionMapper()).insert(captor.capture());
        assertThat(captor.getValue().getAction()).isEqualTo("WITHDRAW");
        assertThat(captor.getValue().getApproverUserId()).isEqualTo(OPERATOR_ID);
    }

    @Test
    void 代行者は差戻し後に再申請でき履歴に代行者が残り第三者は403() {
        EngineFixture fixture = engineFixture(1);
        ApprovalRequest created = createProxyApproval(fixture);
        fixture.engine().returnForRevision(created.getId(), 30L, "直してください");
        // CAS updateでDBがreturnedになる分をmock用にentityへ反映する。
        created.setStatus("returned");

        assertThatThrownBy(() -> fixture.engine().resubmit(created.getId(), 99L, null, null, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);

        ApprovalRequest resubmitted = fixture.engine().resubmit(
                created.getId(), OPERATOR_ID, null, null, null);
        assertThat(resubmitted.getStatus()).isEqualTo("in_review");
        assertThat(resubmitted.getApplicantId()).isEqualTo(TARGET_USER_ID);
        // route再解決の申請者は代行者ではなく対象者で固定する。
        verify(fixture.routeResolver(), org.mockito.Mockito.atLeastOnce()).resolve(
                eq("leave.request"), any(), any(), eq(TARGET_USER_ID), any(LocalDate.class));
        ArgumentCaptor<ApprovalAction> captor = ArgumentCaptor.forClass(ApprovalAction.class);
        verify(fixture.actionMapper(), org.mockito.Mockito.atLeastOnce()).insert(captor.capture());
        assertThat(captor.getAllValues())
                .filteredOn(a -> "RESUBMIT".equals(a.getAction()))
                .singleElement()
                .extracting(ApprovalAction::getApproverUserId).isEqualTo(OPERATOR_ID);
    }

    @Test
    void 対象者のアカウント停止中は代行申請を明確な文言で拒否する() {
        EngineFixture fixture = engineFixture(0);

        assertThatThrownBy(() -> createProxyApproval(fixture))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(403);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.proxy.applicantSuspended");
                });
        verify(fixture.requestMapper(), never()).insert(any(ApprovalRequest.class));
    }
}
