package com.ses.service.expense;

import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.ExpenseRequest;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.LearningPlanMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.expense.impl.ExpenseRequestServiceImpl;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #852: 要員本人が申請中・差戻しの経費申請を取り下げられることの検証。 */
class MyExpenseWithdrawTest {

    private final ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
    private final ApprovalRequestMapper approvalMapper = mock(ApprovalRequestMapper.class);
    private final ApprovalEngineService approvalEngineService = mock(ApprovalEngineService.class);
    private final LearningPlanMapper planMapper = mock(LearningPlanMapper.class);
    private ExpenseRequestServiceImpl service;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        Clock clock = Clock.fixed(Instant.parse("2026-12-21T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        service = new ExpenseRequestServiceImpl(expenseMapper, mock(EngineerMapper.class),
                approvalMapper, mock(DocumentVersionMapper.class), mock(CustomerMapper.class),
                mock(ProjectMapper.class), mock(DocumentLinkCommandService.class),
                mock(ApprovalTargetAdapterRegistry.class), approvalEngineService,
                mock(DocumentService.class), mock(EngineerAccountLinkService.class),
                mock(NotificationService.class), mock(OrganizationScopeService.class),
                mock(DataScopeService.class), clock);
        ReflectionTestUtils.setField(service, "learningPlanMapper", planMapper);
        when(planMapper.selectCount(any())).thenReturn(0L);

        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(13L);
        user.setUsername("member");
        user.setRole("要員");
        com.ses.config.LoginUser principal = new com.ses.config.LoginUser(
                user, List.of(new SimpleGrantedAuthority("ROLE_要員")));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, "n/a", principal.getAuthorities()));
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    private ExpenseRequest expense(String status, Long engineerId) {
        ExpenseRequest expense = new ExpenseRequest();
        expense.setId(7L);
        expense.setEngineerId(engineerId);
        expense.setStatus(status);
        expense.setCategory("交通費");
        expense.setExpenseDate(LocalDate.of(2026, 12, 20));
        expense.setAmount(new BigDecimal("500"));
        expense.setApprovalRequestId(36L);
        expense.setVersion(1);
        return expense;
    }

    private void approval(String status) {
        ApprovalRequest approval = new ApprovalRequest();
        approval.setId(36L);
        approval.setStatus(status);
        approval.setApplicantId(13L);
        when(approvalMapper.selectByIdAndTenant(36L, "default")).thenReturn(approval);
    }

    @Test
    void 申請中は本人が取り下げでき承認申請へ委譲する() {
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense("申請中", 14L));
        approval("in_review");

        ExpenseRequestService.ExpenseRequestDto dto = service.withdraw(14L, 7L, " 間違えました ");

        verify(approvalEngineService).withdraw(36L, 13L, "間違えました");
        assertThat(dto.id()).isEqualTo(7L);
    }

    @Test
    void 差戻しも取り下げできる() {
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense("申請中", 14L));
        approval("returned");

        service.withdraw(14L, 7L, null);

        verify(approvalEngineService).withdraw(36L, 13L, null);
    }

    @Test
    void 二重取下げは409() {
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense("申請中", 14L));
        approval("withdrawn");

        assertThatThrownBy(() -> service.withdraw(14L, 7L, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode(),
                        e -> ((BusinessException) e).getMessageKey())
                .containsExactly(409, "error.expense.alreadyWithdrawn");
        verify(approvalEngineService, never()).withdraw(any(), any(), any());
    }

    @Test
    void 承認済と却下と下書きは取り下げできない() {
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense("申請中", 14L));
        approval("approved");
        assertThatThrownBy(() -> service.withdraw(14L, 7L, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(400);

        approval("rejected");
        assertThatThrownBy(() -> service.withdraw(14L, 7L, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.notWithdrawable");

        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense("下書き", 14L));
        assertThatThrownBy(() -> service.withdraw(14L, 7L, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.notWithdrawable");
        verify(approvalEngineService, never()).withdraw(any(), any(), any());
    }

    @Test
    void 他人の経費は404で存在を漏らさない() {
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense("申請中", 99L));

        assertThatThrownBy(() -> service.withdraw(14L, 7L, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode())
                .isEqualTo(404);
        verify(approvalEngineService, never()).withdraw(any(), any(), any());
    }

    @Test
    void 学習計画費用は経費画面から取り下げできない() {
        when(expenseMapper.selectByIdForTenant(7L, "default")).thenReturn(expense("申請中", 14L));
        when(planMapper.selectCount(any())).thenReturn(1L);

        assertThatThrownBy(() -> service.withdraw(14L, 7L, null))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.learningPlanManaged");
        verify(approvalEngineService, never()).withdraw(any(), any(), any());
    }
}
