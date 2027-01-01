package com.ses.proxy;

import com.ses.common.exception.BusinessException;
import com.ses.dto.attendance.AttendanceDayDto;
import com.ses.entity.EmployeeAttendance;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.SysUser;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.DocumentVersionMapper;
import com.ses.mapper.EmployeeAttendanceBreakMapper;
import com.ses.mapper.EmployeeAttendanceMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.WorkCalendarDayMapper;
import com.ses.service.DocumentService;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalEngineService;
import com.ses.service.approval.ApprovalTargetAdapterRegistry;
import com.ses.service.attendance.AttendanceCalculator;
import com.ses.service.attendance.AttendanceScopeResolver;
import com.ses.service.attendance.overtime.OvertimeComplianceService;
import com.ses.service.document.DocumentLinkCommandService;
import com.ses.service.expense.ExpenseRequestService;
import com.ses.service.expense.impl.ExpenseRequestServiceImpl;
import com.ses.service.impl.AttendanceServiceImpl;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PR #1785 レビュー C組（中1・中2・中4・低1・低5）の回帰。
 * 経費代行下書き一覧API、日次明細の代行入力表示（DTO）、画面契約を固定する。
 */
class ProxyReviewGroupCTest {

    private static final long OPERATOR_ID = 1L;
    private static final long TARGET_ENGINEER_ID = 20L;
    private static final Path RESOURCE_ROOT = Path.of("src/main/resources");

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        for (Class<?> entity : List.of(ExpenseRequest.class, EmployeeAttendance.class)) {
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
                                                     EngineerMapper engineers) {
        Clock clock = Clock.fixed(Instant.parse("2027-01-05T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        return new ExpenseRequestServiceImpl(expenseMapper, engineers,
                mock(com.ses.mapper.ApprovalRequestMapper.class), mock(DocumentVersionMapper.class),
                mock(CustomerMapper.class), mock(ProjectMapper.class),
                mock(DocumentLinkCommandService.class), mock(ApprovalTargetAdapterRegistry.class),
                mock(ApprovalEngineService.class), mock(DocumentService.class),
                mock(EngineerAccountLinkService.class),
                mock(NotificationService.class), mock(OrganizationScopeService.class),
                mock(DataScopeService.class), clock);
    }

    @Test
    void 自分が代行した下書きだけを一覧で返す() {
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
        draft.setCounterpartyName("鉄道会社");
        draft.setInvoiceRegNo("T1234567890123");
        draft.setLedgerOnlyReason("PUBLIC_TRANSIT");
        when(expenseMapper.selectMyProxyDrafts(OPERATOR_ID, "default")).thenReturn(List.of(draft));
        EngineerMapper engineers = mock(EngineerMapper.class);
        Engineer engineer = new Engineer();
        engineer.setId(TARGET_ENGINEER_ID);
        engineer.setFullName("対象 太郎");
        when(engineers.selectByIdsForOwnerTenant(any(), eq("default"))).thenReturn(List.of(engineer));

        List<ExpenseRequestService.ExpenseRequestDto> drafts =
                expenseService(expenseMapper, engineers).listMyProxyDrafts();

        verify(expenseMapper).selectMyProxyDrafts(OPERATOR_ID, "default");
        assertThat(drafts).hasSize(1);
        assertThat(drafts.get(0).id()).isEqualTo(7L);
        assertThat(drafts.get(0).engineerName()).isEqualTo("対象 太郎");
        assertThat(drafts.get(0).proxyUserId()).isEqualTo(OPERATOR_ID);
        assertThat(drafts.get(0).counterpartyName()).isEqualTo("鉄道会社");
        assertThat(drafts.get(0).invoiceRegNo()).isEqualTo("T1234567890123");
        assertThat(drafts.get(0).ledgerOnlyReason()).isEqualTo("PUBLIC_TRANSIT");
    }

    @Test
    void 代行下書き一覧は管理者とHR以外には返さない() {
        authenticate(5L, "営業");
        ExpenseRequestMapper expenseMapper = mock(ExpenseRequestMapper.class);

        assertThatThrownBy(() -> expenseService(expenseMapper, mock(EngineerMapper.class))
                .listMyProxyDrafts())
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.proxy.roleDenied");
        verify(expenseMapper, never()).selectMyProxyDrafts(any(), any());
    }

    @Test
    void 日次明細DTOに代行入力者と氏名が出る() {
        authenticate(OPERATOR_ID, "管理者");
        EmployeeAttendanceMapper dayMapper = mock(EmployeeAttendanceMapper.class);
        EmployeeAttendance day = new EmployeeAttendance();
        day.setId(11L);
        day.setEngineerId(TARGET_ENGINEER_ID);
        day.setWorkDate(LocalDate.of(2026, 12, 10));
        day.setClockIn(LocalTime.of(9, 0));
        day.setClockOut(LocalTime.of(18, 0));
        day.setBreakMinutes(60);
        day.setRegularMinutes(480);
        day.setProxyInputBy(OPERATOR_ID);
        EmployeeAttendance own = new EmployeeAttendance();
        own.setId(12L);
        own.setEngineerId(TARGET_ENGINEER_ID);
        own.setWorkDate(LocalDate.of(2026, 12, 11));
        own.setClockIn(LocalTime.of(9, 0));
        own.setClockOut(LocalTime.of(17, 0));
        own.setBreakMinutes(60);
        own.setRegularMinutes(420);
        when(dayMapper.selectList(any())).thenReturn(List.of(day, own));
        EmployeeAttendanceBreakMapper breakMapper = mock(EmployeeAttendanceBreakMapper.class);
        when(breakMapper.selectList(any())).thenReturn(List.of());
        Clock clock = Clock.fixed(Instant.parse("2027-01-05T00:00:00Z"), ZoneId.of("Asia/Tokyo"));
        AttendanceServiceImpl service = new AttendanceServiceImpl(
                mock(AttendanceMonthMapper.class), dayMapper, breakMapper,
                mock(EngineerMapper.class), mock(EngineerAccountLinkService.class),
                mock(OrganizationScopeService.class), mock(AttendanceCalculator.class),
                mock(AttendanceScopeResolver.class), mock(ApprovalEngineService.class),
                mock(WorkCalendarDayMapper.class), mock(OvertimeComplianceService.class),
                mock(NotificationService.class), clock);
        SysUserMapper userMapper = mock(SysUserMapper.class);
        SysUser proxy = new SysUser();
        proxy.setId(OPERATOR_ID);
        proxy.setTenantId("default");
        proxy.setRealName("代行 花子");
        when(userMapper.selectBatchIds(any())).thenReturn(List.of(proxy));
        ReflectionTestUtils.setField(service, "sysUserMapper", userMapper);

        List<AttendanceDayDto> days = service.managementDays(TARGET_ENGINEER_ID, "2026-12");

        assertThat(days).hasSize(2);
        assertThat(days.get(0).getProxyInputBy()).isEqualTo(OPERATOR_ID);
        assertThat(days.get(0).getProxyInputByName()).isEqualTo("代行 花子");
        assertThat(days.get(1).getProxyInputBy()).isNull();
        assertThat(days.get(1).getProxyInputByName()).isNull();
    }

    @Test
    void 代行3画面は休職中要員も候補に含める() throws IOException {
        assertThat(read("static/js/modules/attendance-management.js"))
                .contains("/api/engineers/options?includeOnLeave=true");
        assertThat(read("static/js/modules/leave-management.js"))
                .contains("/api/engineers/options?includeOnLeave=true");
        assertThat(read("static/js/modules/expense-management.js"))
                .contains("/api/engineers/options?includeOnLeave=true");
    }

    @Test
    void 経費代行は失敗理由を出し下書きを再利用し成功で入力を消す() throws IOException {
        String js = read("static/js/modules/expense-management.js");
        // 中1: 領収書失敗の理由をtoast、下書き再利用、一覧API、成功時クリア
        assertThat(js).contains("error.proxyReceipt = true");
        assertThat(js).contains("SES.toast.error(SES.errorText(error");
        assertThat(js).contains("if (expenseProxyDraftId) {");
        assertThat(js).contains("/api/expense-requests/proxy/applications");
        // 統合: 再開した下書きは提出前に現在の入力で代行修正APIへ更新する
        assertThat(js).contains("updateDraftFromInputs(draftId, engineerId)");
        assertThat(js).contains("SES.api.put('/api/expense-requests/' + encodeURIComponent(draftId) + '/proxy'");
        assertThat(js).contains("clearProxyInputs();");
        assertThat(js).contains(".catch(reportProxyError)");
        // 低1: 項目別文言
        assertThat(js).contains("error.expense.dateRequired");
        assertThat(js).contains("error.expense.amountRequired");
        // 低5: 会計項目を送る
        assertThat(js).contains("counterpartyName:");
        assertThat(js).contains("invoiceRegNo:");
        assertThat(js).contains("ledgerOnlyReason:");
        String html = read("templates/expenses/index.html");
        assertThat(html).contains("expenseProxyCounterparty");
        assertThat(html).contains("expenseProxyInvoiceRegNo");
        assertThat(html).contains("expenseProxyLedgerOnlyReason");
        assertThat(html).contains("expenseProxyDrafts");
    }

    @Test
    void 勤怠代行は既存値を示して確認し日次明細に代行入力を出す() throws IOException {
        String js = read("static/js/modules/attendance-management.js");
        // 中4: 既存値取得→確認→保存。確認できないときは止める
        assertThat(js).contains("/days?month=");
        assertThat(js).contains("attendance.proxy.existingConfirm");
        assertThat(js).contains("existing.breakMinutes");
        // 低1
        assertThat(js).contains("error.attendance.dateRequired");
        // 日次明細の代行入力バッジ（管理・本人）
        assertThat(js).contains("attendance.proxy.inputBadge");
        assertThat(js).contains("day.proxyInputByName");
        String my = read("static/js/modules/attendance-my.js");
        assertThat(my).contains("attendance.proxy.inputBadge");
        assertThat(my).contains("day.proxyInputByName");
        // 低1: 休暇開始日
        assertThat(read("static/js/modules/leave-management.js"))
                .contains("error.leave.startDateRequired");
    }

    @Test
    void 新規文言は4言語に揃う() throws IOException {
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_zh_CN.properties", "messages_ko.properties")) {
            String text = read(bundle);
            for (String key : List.of("attendance.proxy.inputBadge=",
                    "attendance.proxy.existingConfirm=", "expense.proxy.myDrafts=",
                    "expense.proxy.resumeDraft=", "expense.proxy.draftResumed=",
                    "expense.proxy.receiptFailed=", "error.expense.amountRequired=",
                    "error.leave.startDateRequired=", "error.attendance.dateRequired=")) {
                assertThat(text).as(bundle + " " + key).contains(key);
            }
        }
    }

    private String read(String relative) throws IOException {
        return Files.readString(RESOURCE_ROOT.resolve(relative));
    }
}
