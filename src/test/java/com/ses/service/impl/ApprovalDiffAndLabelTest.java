package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.dto.approval.ApprovalDiffItem;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.Invoice;
import com.ses.mapper.ApprovalActionMapper;
import com.ses.mapper.ApprovalDelegationMapper;
import com.ses.mapper.ApprovalRequestMapper;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.MonthlyClosingMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.WorkRecordMapper;
import com.ses.service.ContractService;
import com.ses.service.InvoiceService;
import com.ses.service.MonthlyClosingService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetLabelResolver;
import com.ses.service.approval.RouteSnapshot;
import com.ses.service.approval.RouteStepGroup;
import com.ses.service.attendance.AttendanceReopenApprovalAdapter;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.Authentication;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #615/#616/#617/#618: 承認者が申請内容（変更後の状態・単価・解約日・支払日・経費の内容）と
 * 申請種別・対象名を見て判断できることの回帰。保存済みの旧い差分形も含む。
 */
class ApprovalDiffAndLabelTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
    }

    @AfterEach
    void clear() {
        AccountingTenantContextHolder.clear();
    }

    // ===== #615 契約・BP支払 =====

    @Test
    void 契約の稼動開始は操作名ではなく変更後の状態を出す() {
        ApprovalSnapshot snapshot = contractAdapter(contract("準備中")).snapshot(304L,
                command("operation", "status", "status", "稼動中", "cancelDate", null));

        assertThat(snapshot.diff()).containsOnlyKeys("status");
        assertThat(item(snapshot, "status"))
                .containsEntry("label", "契約状態")
                .containsEntry("before", "準備中")
                .containsEntry("after", "稼動中");
    }

    @Test
    void 契約の解約は解約日を出す() {
        Contract contract = contract("稼動中");
        contract.setEndDate(LocalDate.of(2027, 3, 31));

        ApprovalSnapshot snapshot = contractAdapter(contract).snapshot(304L,
                command("operation", "status", "status", "解約", "cancelDate", "2026-12-31"));

        assertThat(item(snapshot, "status")).containsEntry("after", "解約");
        assertThat(item(snapshot, "cancelDate"))
                .containsEntry("label", "解約日")
                .containsEntry("before", "2027-03-31")
                .containsEntry("after", "2026-12-31");
    }

    @Test
    void 単価改定は売上単価と原価と適用開始月と理由を出す() {
        ApprovalSnapshot snapshot = contractAdapter(contract("稼動中")).snapshot(304L,
                command("operation", "revisePrice", "applyFromMonth", "2027-01",
                        "sellingPrice", new BigDecimal("850000"), "costPrice", new BigDecimal("650000"),
                        "reason", "単価交渉"));

        assertThat(item(snapshot, "sellingPrice"))
                .containsEntry("label", "売上単価")
                .containsEntry("before", new BigDecimal("750000"))
                .containsEntry("after", new BigDecimal("850000"));
        assertThat(item(snapshot, "costPrice"))
                .containsEntry("before", new BigDecimal("600000"))
                .containsEntry("after", new BigDecimal("650000"));
        assertThat(item(snapshot, "applyFromMonth")).containsEntry("after", "2027-01");
        assertThat(item(snapshot, "reason")).containsEntry("after", "単価交渉");
        assertThat(snapshot.diff()).doesNotContainKey("operation");
    }

    @Test
    void BP支払の支払確定は申請者が入れた支払日を出す() {
        BpPayment payment = new BpPayment();
        payment.setId(5L);
        payment.setStatus("未払");
        payment.setVersion(1);
        BpPaymentMapper mapper = mock(BpPaymentMapper.class);
        when(mapper.selectById(5L)).thenReturn(payment);
        BpPaymentApprovalAdapter adapter = new BpPaymentApprovalAdapter(mapper, mock(InvoiceService.class),
                objectMapper, mock(ApprovalOrganizationResolver.class));

        ApprovalSnapshot snapshot = adapter.snapshot(5L,
                command("status", "支払済", "paidDate", LocalDate.of(2026, 12, 25)));

        assertThat(item(snapshot, "status")).containsEntry("before", "未払").containsEntry("after", "支払済");
        assertThat(item(snapshot, "paidDate")).containsEntry("label", "支払日")
                .containsEntry("after", "2026-12-25");
    }

    // ===== #616 請求書の取消 =====

    @Test
    void 請求書の取消は送付済ではなく無効と出す() {
        Invoice invoice = new Invoice();
        invoice.setId(9L);
        invoice.setInvoiceNo("INV-202612-001");
        invoice.setBillingMonth("2026-12");
        invoice.setStatus("送付済");
        invoice.setVersion(2);
        InvoiceMapper mapper = mock(InvoiceMapper.class);
        when(mapper.selectById(9L)).thenReturn(invoice);
        InvoiceApprovalAdapter adapter = new InvoiceApprovalAdapter(mapper, mock(InvoiceService.class),
                objectMapper, mock(ApprovalOrganizationResolver.class));

        ApprovalSnapshot voided = adapter.snapshot(9L, command("operation", "void"));
        assertThat(item(voided, "status"))
                .containsEntry("before", "送付済")
                .containsEntry("after", "無効（取消）");
        assertThat(voided.payload()).containsEntry("invoiceNo", "INV-202612-001");

        invoice.setStatus("未送付");
        ApprovalSnapshot sent = adapter.snapshot(9L,
                command("operation", "send", "status", "送付済", "paidDate", null));
        assertThat(item(sent, "status")).containsEntry("before", "未送付").containsEntry("after", "送付済");
    }

    // ===== #618 経費・勤怠 =====

    @Test
    void 経費申請は状態1行と金額と科目と内容を出す() {
        ExpenseRequest expense = new ExpenseRequest();
        expense.setId(7L);
        expense.setExpenseNo("EXP-1");
        expense.setStatus("下書き");
        expense.setCategory("交通費");
        expense.setAmount(new BigDecimal("12000"));
        expense.setExpenseDate(LocalDate.of(2026, 12, 10));
        expense.setDescription("客先訪問");
        expense.setVersion(1);
        ExpenseRequestMapper mapper = mock(ExpenseRequestMapper.class);
        when(mapper.selectByIdForTenant(7L, "default")).thenReturn(expense);

        ApprovalSnapshot snapshot = new ExpenseRequestApprovalAdapter(mapper, mock(EngineerMapper.class))
                .snapshot(7L, Map.of());

        assertThat(snapshot.diff()).doesNotContainKeys("beforeStatus", "afterStatus");
        assertThat(item(snapshot, "status"))
                .containsEntry("label", "経費申請の状態")
                .containsEntry("before", "下書き")
                .containsEntry("after", "承認済");
        assertThat(item(snapshot, "amount")).containsEntry("after", new BigDecimal("12000"));
        assertThat(item(snapshot, "category")).containsEntry("after", "交通費");
        assertThat(item(snapshot, "description")).containsEntry("after", "客先訪問");
    }

    @Test
    void 勤怠締め解除も内部キーを出さない() {
        AttendanceMonth month = AttendanceMonth.builder().engineerId(20L).organizationId(30L)
                .workMonth(LocalDate.of(2026, 11, 1)).status("締め済").version(3).build();
        month.setId(10L);
        AttendanceMonthMapper mapper = mock(AttendanceMonthMapper.class);
        when(mapper.selectById(10L)).thenReturn(month);

        ApprovalSnapshot snapshot = new AttendanceReopenApprovalAdapter(mapper)
                .snapshot(10L, Map.of("reason", "打刻漏れの訂正"));

        assertThat(snapshot.diff()).doesNotContainKeys("beforeStatus", "afterStatus");
        assertThat(item(snapshot, "status")).containsEntry("before", "締め済").containsEntry("after", "承認済");
        assertThat(item(snapshot, "workMonth")).containsEntry("after", "2026-11");
        assertThat(item(snapshot, "reason")).containsEntry("after", "打刻漏れの訂正");
    }

    @Test
    void 月次締めと締め解除は差分でも区別できる() {
        MonthlyClosingMapper closingMapper = mock(MonthlyClosingMapper.class);
        when(closingMapper.selectClosedMonths("default")).thenReturn(List.of("2026-11"));
        MonthlyClosingApprovalAdapter adapter = new MonthlyClosingApprovalAdapter(
                mock(MonthlyClosingService.class), objectMapper, mock(com.ses.mapper.ApprovalActionMapper.class),
                mock(com.ses.mapper.SysUserMapper.class), closingMapper);

        ApprovalSnapshot confirm = adapter.snapshot(null, command("operation", "confirm", "month", "2026-12"));
        assertThat(item(confirm, "status")).containsEntry("before", "未締め").containsEntry("after", "締め済");

        ApprovalSnapshot reopen = adapter.snapshot(null, command("operation", "reopen", "month", "2026-11"));
        assertThat(item(reopen, "status")).containsEntry("before", "締め済").containsEntry("after", "未締め");
        assertThat(item(reopen, "month")).containsEntry("after", "2026-11");
    }

    // ===== #617 種別・対象名、保存済みの旧い差分 =====

    @Test
    void 詳細は申請種別を申請内容まで分けて出す() throws Exception {
        assertThat(detail("contract.status", "CONTRACT", "{\"status\":\"解約\"}", "{}").requestTypeLabel())
                .isEqualTo("契約の解約");
        assertThat(detail("contract.activate", "CONTRACT", "{\"status\":\"稼動中\"}", "{}").requestTypeLabel())
                .isEqualTo("契約の稼動開始");
        assertThat(detail("contract.revisePrice", "CONTRACT", "{}", "{}").requestTypeLabel())
                .isEqualTo("契約の単価改定");
        assertThat(detail("closing.reopen", "MONTHLY_CLOSING", "{\"month\":\"2026-11\"}", "{}")
                .requestTypeLabel()).isEqualTo("月次締めの解除");
        assertThat(detail("closing.confirm", "MONTHLY_CLOSING", "{\"month\":\"2026-12\"}", "{}")
                .requestTypeLabel()).isEqualTo("月次締めの確定");
        assertThat(detail("invoice.void", "INVOICE", "{\"operation\":\"void\"}", "{}").requestTypeLabel())
                .isEqualTo("請求書の取消");
        assertThat(detail("invoice.send", "INVOICE", "{\"operation\":\"send\"}", "{}").requestTypeLabel())
                .isEqualTo("請求書の送付");
    }

    @Test
    void 旧い契約差分と取消差分と平らな経費差分は申請内容から読み替える() throws Exception {
        var contract = detail("contract.activate", "CONTRACT",
                "{\"operation\":\"status\",\"status\":\"稼動中\",\"cancelDate\":\"\"}",
                "{\"operation\":{\"label\":\"契約操作\",\"before\":\"準備中\",\"after\":\"status\"}}");
        assertThat(contract.diff()).singleElement().satisfies(d -> {
            assertThat(d.label()).isEqualTo("契約状態");
            assertThat(d.before()).isEqualTo("準備中");
            assertThat(d.after()).isEqualTo("稼動中");
        });

        var revise = detail("contract.revisePrice", "CONTRACT",
                "{\"operation\":\"revisePrice\",\"sellingPrice\":850000,\"costPrice\":650000,"
                        + "\"applyFromMonth\":\"2027-01\",\"reason\":\"交渉\"}",
                "{\"operation\":{\"label\":\"契約操作\",\"before\":\"稼動中\",\"after\":\"revisePrice\"}}");
        assertThat(diff(revise.diff(), "sellingPrice").after()).isEqualTo(new BigDecimal("850000"));
        // 原価は閲覧権限が無ければ読み替えても値が出ない
        assertThat(diff(revise.diff(), "costPrice").masked()).isTrue();
        assertThat(diff(revise.diff(), "costPrice").after()).isNull();

        var invoice = detail("invoice.void", "INVOICE", "{\"operation\":\"void\",\"status\":\"送付済\"}",
                "{\"status\":{\"label\":\"請求ステータス\",\"before\":\"送付済\",\"after\":\"送付済\"}}");
        assertThat(diff(invoice.diff(), "status").after()).isEqualTo("無効（取消）");
        assertThat(diff(invoice.diff(), "status").changed()).isTrue();

        var expense = detail("expense.request", "EXPENSE_REQUEST",
                "{\"expenseNo\":\"EXP-1\",\"category\":\"交通費\",\"amount\":12000,"
                        + "\"expenseDate\":\"2026-12-10\",\"description\":\"客先訪問\"}",
                "{\"beforeStatus\":\"下書き\",\"afterStatus\":\"承認済\"}");
        assertThat(expense.diff()).noneMatch(d -> d.field().endsWith("Status"));
        assertThat(diff(expense.diff(), "status").label()).isEqualTo("経費申請の状態");
        assertThat(diff(expense.diff(), "status").before()).isEqualTo("下書き");
        assertThat(diff(expense.diff(), "amount").after()).isEqualTo(12000);
        assertThat(diff(expense.diff(), "amount").changed()).isFalse();
        assertThat(diff(expense.diff(), "description").after()).isEqualTo("客先訪問");

        var bp = detail("bp_payment.confirm", "BP_PAYMENT",
                "{\"status\":\"支払済\",\"paidDate\":\"2026-12-25\"}",
                "{\"status\":{\"label\":\"BP支払ステータス\",\"before\":\"未払\",\"after\":\"支払済\"}}");
        assertThat(diff(bp.diff(), "paidDate").after()).isEqualTo("2026-12-25");
    }

    @Test
    void 対象は契約番号と要員名で出し他tenantの名前は出さない() {
        ContractMapper contracts = mock(ContractMapper.class);
        EngineerMapper engineers = mock(EngineerMapper.class);
        CustomerMapper customers = mock(CustomerMapper.class);
        InvoiceMapper invoices = mock(InvoiceMapper.class);
        ApprovalTargetLabelResolver resolver = new ApprovalTargetLabelResolver(contracts, engineers, customers,
                invoices, mock(BpPaymentMapper.class), mock(WorkRecordMapper.class),
                mock(ExpenseRequestMapper.class), mock(QuotationMapper.class), mock(AttendanceMonthMapper.class));

        Contract contract = contract("準備中");
        contract.setEngineerId(20L);
        contract.setCustomerId(30L);
        when(contracts.selectByIdForTenant(304L, "default")).thenReturn(contract);
        Engineer engineer = new Engineer();
        engineer.setFullName("山田 太郎");
        when(engineers.selectByIdForTenant(20L, "default")).thenReturn(engineer);
        Customer customer = new Customer();
        customer.setCompanyName("株式会社サンプル");
        when(customers.selectByIdForTenant(30L, "default")).thenReturn(customer);

        ApprovalRequest request = ApprovalRequest.builder().targetType("CONTRACT").targetId(304L).build();
        assertThat(resolver.label(request, Map.of(), "default"))
                .isEqualTo("CT-2026-304 / 山田 太郎 / 株式会社サンプル");

        // tenant列の無い請求書は顧客ownershipを確認できなければ名前を出さない
        Invoice invoice = new Invoice();
        invoice.setInvoiceNo("INV-OTHER");
        invoice.setCustomerId(99L);
        when(invoices.selectById(9L)).thenReturn(invoice);
        ApprovalRequest other = ApprovalRequest.builder().targetType("INVOICE").targetId(9L).build();
        assertThat(resolver.label(other, Map.of(), "default")).isNull();
        // 取消後に引けない請求書は申請時payloadの番号を出す
        assertThat(resolver.label(other, Map.of("invoiceNo", "INV-1", "billingMonth", "2026-12"), "default"))
                .isEqualTo("INV-1 / 2026-12");
        assertThat(resolver.label(ApprovalRequest.builder().targetType("MONTHLY_CLOSING").build(),
                Map.of("month", "2026-11"), "default")).isEqualTo("2026-11");
    }

    // ===== helpers =====

    private Contract contract(String status) {
        Contract contract = new Contract();
        contract.setId(304L);
        contract.setContractNo("CT-2026-304");
        contract.setStatus(status);
        contract.setSellingPrice(new BigDecimal("750000"));
        contract.setCostPrice(new BigDecimal("600000"));
        contract.setVersion(1);
        return contract;
    }

    private ContractApprovalAdapter contractAdapter(Contract contract) {
        ContractMapper mapper = mock(ContractMapper.class);
        // snapshot は契約行ロック付きで読む（#631）。
        when(mapper.selectByIdForUpdateForTenant(304L, "default")).thenReturn(contract);
        return new ContractApprovalAdapter(mapper, mock(ContractService.class), objectMapper,
                mock(ApprovalOrganizationResolver.class));
    }

    private Map<String, Object> command(Object... pairs) {
        Map<String, Object> command = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            command.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return command;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> item(ApprovalSnapshot snapshot, String field) {
        return (Map<String, Object>) snapshot.diff().get(field);
    }

    private ApprovalDiffItem diff(List<ApprovalDiffItem> diff, String field) {
        return diff.stream().filter(d -> d.field().equals(field)).findFirst().orElseThrow();
    }

    private com.ses.dto.approval.ApprovalRequestView detail(String requestType, String targetType,
                                                            String payload, String diff) throws Exception {
        ApprovalRequestMapper requestMapper = mock(ApprovalRequestMapper.class);
        ApprovalActionMapper actionMapper = mock(ApprovalActionMapper.class);
        when(actionMapper.selectList(any())).thenReturn(List.of());
        String route = objectMapper.writeValueAsString(new RouteSnapshot(1L, 1, 1L,
                List.of(new RouteStepGroup(1, null, List.of(20L)))));
        ApprovalRequest request = ApprovalRequest.builder().requestNo("AR-1").requestType(requestType)
                .targetType(targetType).targetId(42L).targetVersion(1L).applicantId(10L)
                .organizationId(1L).payloadJson(payload).diffJson(diff).routeSnapshotJson(route)
                .status("in_review").currentStep(1).requestedAt(LocalDateTime.now()).version(0)
                .tenantId("default").build();
        request.setId(1L);
        when(requestMapper.selectByIdAndTenant(1L, "default")).thenReturn(request);
        ApprovalDelegationMapper delegationMapper = mock(ApprovalDelegationMapper.class);
        when(delegationMapper.selectList(any())).thenReturn(List.of());
        ApprovalViewServiceImpl service = new ApprovalViewServiceImpl(requestMapper, actionMapper,
                delegationMapper, objectMapper, mock(AuthorizationService.class));
        return service.detail(1L, 10L, "営業", mock(Authentication.class));
    }
}
