package com.ses.leave;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.entity.Engineer;
import com.ses.entity.LeaveLedger;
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
import com.ses.service.impl.LeaveServiceImpl;
import com.ses.service.leave.LeaveMinutesCalculator;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.epoch.ActorShareLock;
import com.ses.service.security.epoch.OrganizationShareLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #644 申請判定の台帳は FOR UPDATE current read（MySQL RR の snapshot で
 * ロック待ちの間に確定した CONSUME を見落とさない）。照会はロックしない。
 * #639 時間休もカレンダーを通し、未定義日は拒否する。
 */
class LeaveBalanceCurrentReadTest {

    private final LeaveRequestMapper leaveRequestMapper = mock(LeaveRequestMapper.class);
    private final LeaveLedgerMapper leaveLedgerMapper = mock(LeaveLedgerMapper.class);
    private final AttendanceCalculator calculator = mock(AttendanceCalculator.class);
    private LeaveServiceImpl service;

    @BeforeEach
    void setUp() {
        for (Class<?> entity : List.of(LeaveRequest.class, LeaveLedger.class,
                com.ses.entity.AttendanceMonth.class, com.ses.entity.ApprovalRequest.class)) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                    new org.apache.ibatis.builder.MapperBuilderAssistant(
                            new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""), entity);
        }
        EngineerAccountLinkService link = mock(EngineerAccountLinkService.class);
        when(link.findEngineerIdByUserId(9L)).thenReturn(20L);
        AttendanceScopeResolver scope = mock(AttendanceScopeResolver.class);
        when(scope.requireSnapshot(eq(20L), eq(9L), any()))
                .thenReturn(new AttendanceScopeSnapshot(70001L, 30L));
        AttendanceMonthMapper months = mock(AttendanceMonthMapper.class);
        when(months.selectList(any())).thenReturn(List.of());
        EngineerMapper engineers = mock(EngineerMapper.class);
        Engineer engineer = new Engineer();
        engineer.setTenantId("default");
        when(engineers.selectByIdForUpdate(20L)).thenReturn(engineer);
        when(engineers.selectById(20L)).thenReturn(engineer);
        SystemConfigService config = mock(SystemConfigService.class);
        when(config.getString(eq("leave.balance.source"), any())).thenReturn("internal");
        when(config.getString(eq("leave.balance.types"), any())).thenReturn("有給");
        when(leaveRequestMapper.selectList(any())).thenReturn(List.of());
        when(calculator.scheduledMinutesOrNull(any(), any(), any(), any())).thenReturn(480);
        service = new LeaveServiceImpl(leaveRequestMapper, leaveLedgerMapper,
                mock(ApprovalRequestMapper.class), months, engineers, link, scope, calculator,
                mock(OrganizationScopeService.class), mock(ApprovalEngineService.class), config,
                mock(OrganizationShareLock.class), mock(ActorShareLock.class),
                mock(MonthlyClosingService.class));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("9", "n/a",
                        List.of(new SimpleGrantedAuthority("ROLE_要員"))));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 申請判定の台帳は申請行の後のFOR_UPDATEで確定済み消化を見る() {
        // current read が返す台帳: 付与480分を他transactionの承認が消化済み。
        // snapshot（消化前）のままなら480分申請が通ってしまう場面。
        when(leaveLedgerMapper.selectList(any())).thenReturn(List.of(
                ledger("GRANT", 480), ledger("CONSUME", 480)));
        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setLeaveType("有給");
        request.setStartDate(LocalDate.of(2026, 12, 21));
        request.setEndDate(LocalDate.of(2026, 12, 21));

        assertThatThrownBy(() -> service.apply(request))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.leave.balanceInsufficient");

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<LeaveLedger>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        InOrder order = inOrder(leaveRequestMapper, leaveLedgerMapper);
        // 重複検査・申請中分の申請行ロックが先、台帳ロックが後（取消承認と同順）。
        order.verify(leaveRequestMapper, org.mockito.Mockito.times(2)).selectList(any());
        order.verify(leaveLedgerMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).contains("FOR UPDATE");
    }

    @Test
    void 残数照会の台帳はロックしない() {
        when(leaveLedgerMapper.selectList(any())).thenReturn(List.of(ledger("GRANT", 480)));

        assertThat(service.myBalance()).singleElement()
                .extracting(dto -> dto.getBalanceMinutes()).isEqualTo(480);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<LambdaQueryWrapper<LeaveLedger>> captor =
                ArgumentCaptor.forClass(LambdaQueryWrapper.class);
        verify(leaveLedgerMapper).selectList(captor.capture());
        assertThat(captor.getValue().getSqlSegment()).doesNotContain("FOR UPDATE");
    }

    @Test
    void 未定義日の時間休は全日と同じく拒否し定義済み休日は従来どおり受け付ける() {
        LeaveRequest hourly = LeaveRequest.builder().engineerId(20L).legalEntityId(70001L)
                .organizationId(30L).leaveType("時間休")
                .startDate(LocalDate.of(2026, 12, 21)).endDate(LocalDate.of(2026, 12, 21))
                .startTime(LocalTime.of(10, 0)).endTime(LocalTime.of(12, 0)).build();
        AttendanceCalculator undefined = mock(AttendanceCalculator.class);
        when(undefined.scheduledMinutesOrNull(any(), any(), any(), any()))
                .thenThrow(BusinessException.of(400, "error.attendance.calendarDayUnknown"));
        assertThatThrownBy(() -> LeaveMinutesCalculator.dayMinutes(hourly, undefined))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.attendance.calendarDayUnknown");

        // 定義済みの休日（所定なし=null）の口径は変えない。
        AttendanceCalculator holiday = mock(AttendanceCalculator.class);
        when(holiday.scheduledMinutesOrNull(any(), any(), any(), any())).thenReturn(null);
        assertThat(LeaveMinutesCalculator.dayMinutes(hourly, holiday))
                .containsEntry(LocalDate.of(2026, 12, 21), 120);
    }

    private LeaveLedger ledger(String type, int minutes) {
        return LeaveLedger.builder().engineerId(20L).leaveType("有給")
                .ledgerType(type).amountMinutes(minutes).build();
    }
}
