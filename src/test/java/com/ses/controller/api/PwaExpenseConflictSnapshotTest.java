package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ses.entity.ExpenseRequest;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.EmployeeAttendanceMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.WorkRecordDailyMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.AttendanceService;
import com.ses.service.WorkRecordService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.changerequest.EngineerChangeRequestService;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.pwa.PwaClientMutationLedgerService;
import com.ses.service.pwa.PwaMutationTransactionService;
import com.ses.service.pwa.PwaUserContextService;
import jakarta.servlet.http.HttpServletRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PR #1606中1: 経費の409競合で、サーバー側の現在値（日付・費目・支払先・
 * インボイス登録有無・登録番号など）が差分へ入ること。
 * snapshotに無い項目は競合画面でサーバー側が「（未入力）」と出て、
 * 違いに気付かず上書きできてしまう。
 */
@ExtendWith(MockitoExtension.class)
class PwaExpenseConflictSnapshotTest {

    @Mock private PwaClientMutationLedgerService ledger;
    @Spy private PwaMutationTransactionService transactionService = new PwaMutationTransactionService();
    @Mock private ObjectMapper objectMapper;
    @Mock private AttendanceService attendanceService;
    @Mock private WorkRecordService workRecordService;
    @Mock private ExpenseRequestService expenseRequestService;
    @Mock private EngineerChangeRequestService changeRequestService;
    @Mock private AttendanceMonthMapper attendanceMonthMapper;
    @Mock private EmployeeAttendanceMapper employeeAttendanceMapper;
    @Mock private ContractMapper contractMapper;
    @Mock private WorkRecordMapper workRecordMapper;
    @Mock private WorkRecordDailyMapper workRecordDailyMapper;
    @Mock private ExpenseRequestMapper expenseRequestMapper;
    @Mock private EngineerMapper engineerMapper;
    @Mock private HttpServletRequest httpRequest;

    @InjectMocks
    private PwaMutationApiController controller;

    @BeforeEach
    void bindTenant() {
        AccountingTenantContextHolder.setTenantId("tenant-a");
    }

    @AfterEach
    void clearTenant() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void expenseの409は日付費目支払先インボイス項目のserver値を差分へ含める() {
        ObjectMapper realMapper = new ObjectMapper().findAndRegisterModules();
        when(objectMapper.convertValue(any(), eq(Map.class)))
                .thenAnswer(invocation -> realMapper.convertValue(invocation.getArgument(0), Map.class));
        ObjectNode payload = new ObjectMapper().createObjectNode()
                .put("id", 456L).put("expenseDate", "2026-08-28").put("category", "交通費")
                .put("amount", "1000").put("description", "端末値")
                .put("counterpartyName", "端末の店").put("hasInvoiceReg", 0)
                .putNull("invoiceRegNo");
        PwaMutationApiController.PwaMutationCommandBody body =
                new PwaMutationApiController.PwaMutationCommandBody("expense", "2026-08", payload);
        PwaUserContextService.CurrentContext context =
                new PwaUserContextService.CurrentContext(7L, 9L, "scope-A");
        when(ledger.claim(any(), any(), any(), any(), any()))
                .thenReturn(new PwaClientMutationLedgerService.Claim(11L, context, false, null));
        ExpenseRequest row = new ExpenseRequest();
        row.setId(456L);
        row.setEngineerId(9L);
        row.setExpenseDate(LocalDate.of(2026, 8, 27));
        row.setCategory("立替経費");
        row.setAmount(new BigDecimal("1000"));
        row.setCustomerId(21L);
        row.setProjectId(31L);
        row.setDescription("server値");
        row.setCounterpartyName("サーバーの店");
        row.setHasInvoiceReg(1);
        row.setInvoiceRegNo("T1234567890123");
        row.setStatus("下書き");
        row.setVersion(4);
        when(expenseRequestMapper.selectByIdForUpdateForTenant(456L, "tenant-a")).thenReturn(row);

        assertThatThrownBy(() -> controller.updateExpenseDraft(456L, body, "req-expense-conflict",
                "a".repeat(64), 3, System.currentTimeMillis(), "scope-A"))
                .isInstanceOf(com.ses.common.exception.PwaConflictException.class)
                .satisfies(error -> {
                    Object data = ((com.ses.common.exception.PwaConflictException) error).getData();
                    assertThat(data.toString()).contains(
                            "name=expenseDate, serverValue=2026-08-27, clientValue=2026-08-28",
                            "name=category, serverValue=立替経費, clientValue=交通費",
                            "name=counterpartyName, serverValue=サーバーの店, clientValue=端末の店",
                            "name=hasInvoiceReg, serverValue=1, clientValue=0",
                            "name=invoiceRegNo, serverValue=T1234567890123, clientValue=null",
                            "name=customerId, serverValue=21",
                            "name=projectId, serverValue=31");
                });
        verify(ledger).abandon(11L);
    }
}
