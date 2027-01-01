package com.ses.proxy;

import com.ses.common.exception.BusinessException;
import com.ses.dto.leave.LeaveApplyRequest;
import com.ses.dto.leave.LeaveDto;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.LeaveRequest;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.LeaveLedgerMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.NotificationService;
import com.ses.service.SystemConfigService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.attendance.AttendanceCalculator;
import com.ses.service.attendance.AttendanceScopeResolver;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.expense.impl.ExpenseRequestServiceImpl;
import com.ses.service.impl.LeaveServiceImpl;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import com.ses.service.security.epoch.ActorShareLock;
import com.ses.service.security.epoch.OrganizationShareLock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PR #1785 再レビュー B組（高3・中1・中2）の回帰。
 * 経費下書きの要員固定と不一致400、代行申請一覧（差戻し含む）の画面導線、
 * 「自動（科目の既定）」=null送信を、serviceとJS実行の両方で固定する。
 */
class ProxyReview2GroupBTest {

    private static final long OPERATOR_ID = 1L;
    private static final long TARGET_ENGINEER_ID = 20L;
    private static final long OTHER_ENGINEER_ID = 21L;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        for (Class<?> entity : List.of(ExpenseRequest.class, LeaveRequest.class,
                ApprovalRequest.class)) {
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

    private ExpenseRequestServiceImpl expenseService(ExpenseRequestMapper expenseMapper,
                                                     EngineerMapper engineers,
                                                     ApprovalRequestMapper approvals) {
        Clock clock = Clock.fixed(Instant.parse("2027-01-05T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        return new ExpenseRequestServiceImpl(expenseMapper, engineers, approvals,
                mock(DocumentVersionMapper.class), mock(CustomerMapper.class),
                mock(ProjectMapper.class), mock(DocumentLinkCommandService.class),
                mock(ApprovalTargetAdapterRegistry.class), mock(ApprovalEngineService.class),
                mock(DocumentService.class), mock(EngineerAccountLinkService.class),
                mock(NotificationService.class), mock(OrganizationScopeService.class),
                mock(DataScopeService.class), clock);
    }

    private ExpenseRequest proxyExpense() {
        ExpenseRequest expense = new ExpenseRequest();
        expense.setId(101L);
        expense.setEngineerId(TARGET_ENGINEER_ID);
        expense.setProxyUserId(OPERATOR_ID);
        expense.setStatus("下書き");
        expense.setCategory("交通費");
        expense.setExpenseDate(LocalDate.of(2027, 1, 4));
        expense.setAmount(new BigDecimal("1000"));
        expense.setVersion(0);
        return expense;
    }

    @Test
    void 経費代行の修正で要員が違えば400で上書きしない() {
        authenticate(OPERATOR_ID, "HR");
        ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
        when(expenseMapper.selectByIdForTenant(101L, "default")).thenReturn(proxyExpense());
        ExpenseRequestServiceImpl service = expenseService(expenseMapper,
                mock(EngineerMapper.class), mock(ApprovalRequestMapper.class));

        // 高3の手順そのもの: Aの下書きへBの内容を送る。
        assertThatThrownBy(() -> service.updateDraftOnBehalf(101L, OTHER_ENGINEER_ID,
                new ExpenseRequestService.ExpenseDraftCommand(
                        LocalDate.of(2027, 1, 4), "交通費", new BigDecimal("9999"),
                        null, null, "Bの金額")))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        verify(expenseMapper, never()).update(any(), any());
    }

    @Test
    void 経費代行一覧は差戻しも返し第三者には返さない() {
        authenticate(OPERATOR_ID, "HR");
        ExpenseRequest returned = proxyExpense();
        returned.setId(202L);
        returned.setStatus("申請中");
        returned.setApprovalRequestId(99L);
        ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);
        when(expenseMapper.selectMyProxyApplications(OPERATOR_ID, "default"))
                .thenReturn(List.of(returned));
        EngineerMapper engineers = mock(EngineerMapper.class);
        Engineer engineer = new Engineer();
        engineer.setId(TARGET_ENGINEER_ID);
        engineer.setFullName("対象 太郎");
        when(engineers.selectByIdsForOwnerTenant(any(), eq("default"))).thenReturn(List.of(engineer));
        ApprovalRequestMapper approvals = mock(ApprovalRequestMapper.class);
        ApprovalRequest approval = new ApprovalRequest();
        approval.setId(99L);
        approval.setStatus("returned");
        when(approvals.selectByIdAndTenant(99L, "default")).thenReturn(approval);

        List<ExpenseRequestService.ExpenseRequestDto> rows =
                expenseService(expenseMapper, engineers, approvals).listMyProxyApplications();

        verify(expenseMapper).selectMyProxyApplications(OPERATOR_ID, "default");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).approvalStatus()).isEqualTo("returned");
        assertThat(rows.get(0).engineerName()).isEqualTo("対象 太郎");

        authenticate(5L, "営業");
        assertThatThrownBy(() -> expenseService(expenseMapper, engineers, approvals)
                .listMyProxyApplications())
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);
    }

    private LeaveServiceImpl leaveService(LeaveRequestMapper leaveMapper,
                                          EngineerMapper engineers,
                                          ApprovalRequestMapper approvals) {
        return new LeaveServiceImpl(leaveMapper, mock(LeaveLedgerMapper.class), approvals,
                mock(AttendanceMonthMapper.class), engineers,
                mock(EngineerAccountLinkService.class), mock(AttendanceScopeResolver.class),
                mock(AttendanceCalculator.class), mock(OrganizationScopeService.class),
                mock(ApprovalEngineService.class), mock(SystemConfigService.class),
                mock(OrganizationShareLock.class), mock(ActorShareLock.class),
                mock(MonthlyClosingService.class));
    }

    @Test
    void 休暇代行の差戻し一覧は代行者本人分だけを返す() {
        authenticate(OPERATOR_ID, "HR");
        LeaveRequest leave = new LeaveRequest();
        leave.setId(5L);
        leave.setEngineerId(TARGET_ENGINEER_ID);
        leave.setLeaveType("有給");
        leave.setStartDate(LocalDate.of(2027, 1, 12));
        leave.setEndDate(LocalDate.of(2027, 1, 12));
        leave.setRequestedMinutes(480);
        leave.setStatus("申請中");
        leave.setApprovalRequestId(55L);
        leave.setProxyUserId(OPERATOR_ID);
        leave.setVersion(0);
        LeaveRequestMapper leaveMapper = mock(LeaveRequestMapper.class);
        when(leaveMapper.selectMyProxyReturned(OPERATOR_ID, "default")).thenReturn(List.of(leave));
        EngineerMapper engineers = mock(EngineerMapper.class);
        Engineer engineer = new Engineer();
        engineer.setId(TARGET_ENGINEER_ID);
        engineer.setFullName("対象 太郎");
        when(engineers.selectBatchIds(any())).thenReturn(List.of(engineer));
        ApprovalRequestMapper approvals = mock(ApprovalRequestMapper.class);
        ApprovalRequest approval = new ApprovalRequest();
        approval.setId(55L);
        approval.setTargetId(999L);
        approval.setStatus("returned");
        when(approvals.selectList(any())).thenReturn(List.of(approval));

        List<LeaveDto> rows = leaveService(leaveMapper, engineers, approvals).listMyProxyReturned();

        verify(leaveMapper).selectMyProxyReturned(OPERATOR_ID, "default");
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).getApprovalStatus()).isEqualTo("returned");
        assertThat(rows.get(0).getEngineerName()).isEqualTo("対象 太郎");

        authenticate(5L, "マネージャー");
        assertThatThrownBy(() -> leaveService(leaveMapper, engineers, approvals)
                .listMyProxyReturned())
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(403);
    }

    @Test
    void 休暇代行の修正で要員が違えば400で上書きしない() {
        authenticate(OPERATOR_ID, "管理者");
        LeaveRequest leave = new LeaveRequest();
        leave.setId(5L);
        leave.setEngineerId(TARGET_ENGINEER_ID);
        leave.setProxyUserId(OPERATOR_ID);
        leave.setStatus("申請中");
        leave.setApprovalRequestId(55L);
        leave.setVersion(0);
        LeaveRequestMapper leaveMapper = mock(LeaveRequestMapper.class);
        when(leaveMapper.selectById(5L)).thenReturn(leave);
        LeaveApplyRequest request = new LeaveApplyRequest();
        request.setEngineerId(OTHER_ENGINEER_ID);
        request.setLeaveType("有給");
        request.setStartDate(LocalDate.of(2027, 1, 13));
        request.setEndDate(LocalDate.of(2027, 1, 13));

        assertThatThrownBy(() -> leaveService(leaveMapper, mock(EngineerMapper.class),
                mock(ApprovalRequestMapper.class)).updateReturned(5L, request))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(400);
        verify(leaveMapper, never()).update(any(), any());
    }

    @Test
    void 経費と休暇の代行画面JSを実行して確認する() throws Exception {
        if ("true".equalsIgnoreCase(System.getenv("CI"))) {
            assertTrue(nodeAvailable(), "CI環境では Node.js が必須です");
        } else {
            assumeTrue(nodeAvailable(), "Node.js が利用できないためskipします");
        }
        for (String script : List.of("expense-proxy-draft-test.js", "leave-proxy-returned-test.js")) {
            Process p = new ProcessBuilder("node", "src/test/resources/js/" + script)
                    .redirectErrorStream(true).directory(Path.of(".").toFile()).start();
            String out = new String(p.getInputStream().readAllBytes());
            assertEquals(0, p.waitFor(), script + ": " + out);
        }
    }

    @Test
    void 新規文言は4言語に揃い中国語に要員が残らない() throws IOException {
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            String text = Files.readString(Path.of("src/main/resources", bundle));
            for (String key : List.of("expense.ledgerOnly.auto=", "expense.proxy.newDraft=",
                    "expense.proxy.myApplications=", "expense.proxy.editAndResubmit=",
                    "expense.proxy.applicationResumed=", "error.proxy.engineerMismatch=",
                    "error.proxy.notProxyOwner=", "leave.proxy.myReturned=",
                    "leave.proxy.editReturned=", "leave.proxy.returnedResumed=")) {
                assertThat(text).as(bundle + " " + key).contains(key);
            }
            if (bundle.contains("zh")) {
                for (String line : text.split("\n")) {
                    if (line.startsWith("error.proxy.engineerMismatch=")
                            || line.startsWith("leave.proxy.")) {
                        assertThat(line).doesNotContain("要員");
                    }
                }
            }
        }
    }

    private static boolean nodeAvailable() {
        try {
            Process p = new ProcessBuilder("node", "--version").redirectErrorStream(true).start();
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        }
    }
}
