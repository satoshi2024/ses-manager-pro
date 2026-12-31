package com.ses.service.expense;

import com.ses.config.gl.GeneralLedgerProperties;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.gl.GlAutoPostingService;
import com.ses.service.impl.ExpenseRequestApprovalAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #1661 経費自動仕訳の起票者（入力者・確定者）は申請要員でなく最終承認者。
 * 請求書仕訳が送付承認者を起票者にするのと同型に揃える。
 */
class ExpenseApprovalPostingActorTest {

    private static final Long APPLICANT_ID = 111L;
    private static final Long APPROVER_ID = 777L;

    private final ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
    private final EngineerMapper engineerMapper = mock(EngineerMapper.class);
    private final GlAutoPostingService glAutoPostingService = mock(GlAutoPostingService.class);
    private ExpenseRequestApprovalAdapter adapter;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        adapter = new ExpenseRequestApprovalAdapter(expenseMapper, engineerMapper);

        ExpenseRequest expense = new ExpenseRequest();
        expense.setId(50L);
        expense.setEngineerId(20L);
        expense.setStatus(ExpenseRequestService.STATUS_APPLIED);
        expense.setCategory("交通費");
        expense.setAmount(new BigDecimal("11000"));
        expense.setExpenseDate(LocalDate.of(2026, 12, 20));
        expense.setVersion(3);
        when(expenseMapper.selectByIdForTenant(50L, "default")).thenReturn(expense);
        when(expenseMapper.update(isNull(), any())).thenReturn(1);

        Engineer engineer = new Engineer();
        engineer.setId(20L);
        engineer.setLegalEntityId(9001L);
        when(engineerMapper.selectByIdForTenant(20L, "default")).thenReturn(engineer);

        GeneralLedgerProperties properties = new GeneralLedgerProperties();
        properties.setEnabled(true);
        ReflectionTestUtils.setField(adapter, "generalLedgerProperties", properties);
        ReflectionTestUtils.setField(adapter, "glAutoPostingService", glAutoPostingService);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 最終承認時の自動仕訳起票者は申請者でなく承認者() {
        ApprovalRequest request = new ApprovalRequest();
        request.setTargetId(50L);
        request.setTargetVersion(3L);
        request.setApplicantId(APPLICANT_ID);

        adapter.applyApproved(request, APPROVER_ID);

        ArgumentCaptor<Long> actor = ArgumentCaptor.forClass(Long.class);
        verify(glAutoPostingService).enqueue(eq("default"), eq(9001L),
                eq(GlAutoPostingService.SRC_EXPENSE_REQUEST), eq(50L),
                eq(GlAutoPostingService.EVT_EXPENSE_APPROVED),
                eq(LocalDate.of(2026, 12, 20)), isNull(), actor.capture());
        assertThat(actor.getValue()).isEqualTo(APPROVER_ID);
    }
}
