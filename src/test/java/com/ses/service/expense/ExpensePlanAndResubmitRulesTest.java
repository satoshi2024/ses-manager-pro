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
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.expense.impl.ExpenseRequestServiceImpl;
import com.ses.service.impl.ExpenseRequestApprovalAdapter;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #645 学習計画費用は本人編集・通常申請で出し直せず計画側へ誘導する。
 * #640 再申請・汎用承認の再申請（adapter snapshot）・最終承認でも上限と未来日を検証する。
 */
class ExpensePlanAndResubmitRulesTest {

    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-12-15T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
    private static final LocalDate PAST = LocalDate.of(2026, 12, 10);
    private static final LocalDate FUTURE = LocalDate.of(2027, 1, 20);

    private final ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
    private final ApprovalRequestMapper approvalMapper = mock(ApprovalRequestMapper.class);
    private final LearningPlanMapper planMapper = mock(LearningPlanMapper.class);
    private ExpenseRequestServiceImpl service;
    private ExpenseRequestApprovalAdapter adapter;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        service = new ExpenseRequestServiceImpl(expenseMapper, mock(EngineerMapper.class),
                approvalMapper, mock(DocumentVersionMapper.class), mock(CustomerMapper.class),
                mock(ProjectMapper.class), mock(DocumentLinkCommandService.class),
                mock(ApprovalTargetAdapterRegistry.class), mock(ApprovalEngineService.class),
                mock(DocumentService.class), mock(EngineerAccountLinkService.class),
                mock(NotificationService.class), mock(OrganizationScopeService.class),
                mock(DataScopeService.class), CLOCK);
        ReflectionTestUtils.setField(service, "learningPlanMapper", planMapper);
        adapter = new ExpenseRequestApprovalAdapter(expenseMapper, mock(EngineerMapper.class));
        ReflectionTestUtils.setField(adapter, "learningPlanMapper", planMapper);
        ReflectionTestUtils.setField(adapter, "clock", CLOCK);
    }

    @AfterEach
    void tearDown() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 却下された学習計画費用は本人編集で下書きへ戻せない() {
        ExpenseRequest expense = expense("申請中", FUTURE, "100000");
        expense.setApprovalRequestId(70L);
        when(expenseMapper.selectByIdForTenant(50L, "default")).thenReturn(expense);
        ApprovalRequest rejected = new ApprovalRequest();
        rejected.setId(70L);
        rejected.setStatus("rejected");
        when(approvalMapper.selectByIdAndTenant(70L, "default")).thenReturn(rejected);
        planExpense(true);

        assertThatThrownBy(() -> service.updateDraft(20L, 50L,
                new ExpenseRequestService.ExpenseDraftCommand(PAST, "研修費",
                        new BigDecimal("90000"), null, null, "直した")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.learningPlanManaged");
        verify(expenseMapper, never()).update(any(), any());
    }

    @Test
    void 学習計画費用の通常申請と削除も受けない() {
        when(expenseMapper.selectByIdForTenant(50L, "default"))
                .thenReturn(expense("下書き", FUTURE, "100000"));
        planExpense(true);

        assertThatThrownBy(() -> service.submit(20L, 50L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.learningPlanManaged");
        assertThatThrownBy(() -> service.deleteDraft(20L, 50L))
                .isInstanceOf(BusinessException.class);
        verify(expenseMapper, never()).deleteById(any());
    }

    @Test
    void 上限超過と未来日の再申請は400になる() {
        planExpense(false);
        when(expenseMapper.selectByIdForTenant(50L, "default"))
                .thenReturn(expense("申請中", PAST, "10000001"));
        assertThatThrownBy(() -> service.resubmit(20L, 50L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.expense.amountTooLarge");
                });

        when(expenseMapper.selectByIdForTenant(50L, "default"))
                .thenReturn(expense("申請中", FUTURE, "100000"));
        assertThatThrownBy(() -> service.resubmit(20L, 50L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.futureDate");
    }

    @Test
    void 計画費用の差戻し再申請は予定費用として未来日を許すが上限は許さない() {
        ExpenseRequest expense = expense("申請中", FUTURE, "100000");
        expense.setApprovalRequestId(70L);
        when(expenseMapper.selectByIdForTenant(50L, "default")).thenReturn(expense);
        ApprovalRequest returned = new ApprovalRequest();
        returned.setId(70L);
        returned.setStatus("returned");
        when(approvalMapper.selectByIdAndTenant(70L, "default")).thenReturn(returned);
        planExpense(true);

        assertThat(service.resubmit(20L, 50L).id()).isEqualTo(50L);

        expense.setAmount(new BigDecimal("10000001"));
        assertThatThrownBy(() -> service.resubmit(20L, 50L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.amountTooLarge");
    }

    @Test
    void 汎用承認の再申請は現在値のsnapshotで上限と未来日を検証する() {
        // engineは revalidateVersionOnRequest のadapterだけ、versionが進んでいない
        // 差戻しでも現在値からsnapshotを再生成して validateBeforeRequest を通す。
        assertThat(adapter.revalidateVersionOnRequest()).isTrue();
        planExpense(false);
        when(expenseMapper.selectByIdForTenant(50L, "default"))
                .thenReturn(expense("申請中", PAST, "99900000000"));
        assertThatThrownBy(() -> adapter.snapshot(50L, Map.of()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.amountTooLarge");

        when(expenseMapper.selectByIdForTenant(50L, "default"))
                .thenReturn(expense("申請中", FUTURE, "100000"));
        assertThatThrownBy(() -> adapter.snapshot(50L, Map.of()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.futureDate");

        // 学習計画の予定費用は未来日でもsnapshotを作れる。
        planExpense(true);
        assertThat(adapter.snapshot(50L, Map.of()).amountSnapshot())
                .isEqualByComparingTo("100000");

        assertThatThrownBy(() -> adapter.validateBeforeRequest(new ApprovalSnapshot(
                1L, new BigDecimal("10000001"), null, Map.of(), Map.of())))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void 最終承認でも上限超過を通さず承認者へ差戻しを案内する() {
        planExpense(false);
        when(expenseMapper.selectByIdForTenant(50L, "default"))
                .thenReturn(expense("申請中", PAST, "10000001"));
        ApprovalRequest request = new ApprovalRequest();
        request.setTargetId(50L);
        request.setTargetVersion(1L);

        // 判定は申請時と同じで400のまま。文言だけ承認者向け（差戻して修正を依頼する）にする。
        assertThatThrownBy(() -> adapter.applyApproved(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.expense.approvalAmountTooLarge");
                });
        verify(expenseMapper, never()).update(any(), any());
    }

    @Test
    void 最終承認でも未来日を通さず承認者へ差戻しを案内する() {
        planExpense(false);
        when(expenseMapper.selectByIdForTenant(50L, "default"))
                .thenReturn(expense("申請中", FUTURE, "100000"));
        ApprovalRequest request = new ApprovalRequest();
        request.setTargetId(50L);
        request.setTargetVersion(1L);

        assertThatThrownBy(() -> adapter.applyApproved(request))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.expense.approvalFutureDate");
                });
        verify(expenseMapper, never()).update(any(), any());
    }

    @Test
    void 領収書なしの申請と再申請は科目によらず拒否される() {
        // #735: 領収書は全科目必須（仕様判断。科目例外なし）。
        planExpense(false);
        ExpenseRequest draft = expense("下書き", PAST, "1280");
        draft.setCategory("交通費");
        when(expenseMapper.selectByIdForTenant(50L, "default")).thenReturn(draft);
        assertThatThrownBy(() -> service.submit(20L, 50L))
                .isInstanceOf(BusinessException.class)
                .satisfies(e -> {
                    assertThat(((BusinessException) e).getCode()).isEqualTo(400);
                    assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.expense.receiptRequiredForSubmit");
                });

        ExpenseRequest returnedExpense = expense("申請中", PAST, "1280");
        returnedExpense.setApprovalRequestId(70L);
        when(expenseMapper.selectByIdForTenant(50L, "default")).thenReturn(returnedExpense);
        assertThatThrownBy(() -> service.resubmit(20L, 50L))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.receiptRequiredForSubmit");

        // 汎用承認画面からの申請（adapter snapshot）でも素通りしない。
        assertThatThrownBy(() -> adapter.snapshot(50L, Map.of()))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.expense.receiptRequiredForSubmit");
    }

    @Test
    void 学習計画の予定費用は領収書なしでも申請できる() {
        // 予定費用は申請時点で領収書が存在し得ないため #735 の対象外。
        planExpense(true);
        when(expenseMapper.selectByIdForTenant(50L, "default"))
                .thenReturn(expense("申請中", FUTURE, "100000"));
        assertThat(adapter.snapshot(50L, Map.of()).amountSnapshot())
                .isEqualByComparingTo("100000");
    }

    private void planExpense(boolean planned) {
        when(planMapper.selectCount(any())).thenReturn(planned ? 1L : 0L);
    }

    private ExpenseRequest expense(String status, LocalDate date, String amount) {
        ExpenseRequest expense = new ExpenseRequest();
        expense.setId(50L);
        expense.setEngineerId(20L);
        expense.setStatus(status);
        expense.setCategory("研修費");
        expense.setExpenseDate(date);
        expense.setAmount(new BigDecimal(amount));
        expense.setVersion(1);
        return expense;
    }
}
