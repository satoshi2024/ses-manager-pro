package com.ses.service.approval;

import com.ses.entity.Acceptance;
import com.ses.entity.AllocationPlan;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.EngineerChangeRequest;
import com.ses.entity.LeaveRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.Invoice;
import com.ses.entity.Quotation;
import com.ses.entity.WorkRecord;
import com.ses.mapper.AcceptanceMapper;
import com.ses.mapper.AllocationPlanMapper;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.EngineerChangeRequestMapper;
import com.ses.mapper.LeaveRequestMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.WorkRecordMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * 承認一覧・詳細の「対象」を内部IDではなく契約番号・要員名などで出す（#617）。
 *
 * <p>呼出元は申請の可視性（申請者・承認者・代理・管理者）を検証済みで、ここは
 * 現在tenantの境界を越えて読まないことだけを守る。tenant列を持たない対象
 * （請求書・見積・勤怠月）は顧客／要員のownershipで現在tenantを確認できなければ
 * 名前を出さない。対象が消えている場合（取消済み請求書等）は申請時payloadに
 * 残した番号へ落とし、それも無ければ {@code null}（画面は内部IDを出す）。</p>
 */
@Component
public class ApprovalTargetLabelResolver {

    private final ContractMapper contractMapper;
    private final EngineerMapper engineerMapper;
    private final CustomerMapper customerMapper;
    private final InvoiceMapper invoiceMapper;
    private final BpPaymentMapper bpPaymentMapper;
    private final WorkRecordMapper workRecordMapper;
    private final ExpenseRequestMapper expenseRequestMapper;
    private final QuotationMapper quotationMapper;
    private final AttendanceMonthMapper attendanceMonthMapper;
    private final AcceptanceMapper acceptanceMapper;
    private final LeaveRequestMapper leaveRequestMapper;
    private final AllocationPlanMapper allocationPlanMapper;
    private final EngineerChangeRequestMapper changeRequestMapper;

    /** 休暇と出勤記録の競合表示（#1134）。テストslice互換のため任意注入。 */
    @Autowired(required = false)
    private com.ses.mapper.EmployeeAttendanceMapper employeeAttendanceMapper;

    @Autowired
    public ApprovalTargetLabelResolver(ContractMapper contractMapper, EngineerMapper engineerMapper,
                                       CustomerMapper customerMapper, InvoiceMapper invoiceMapper,
                                       BpPaymentMapper bpPaymentMapper, WorkRecordMapper workRecordMapper,
                                       ExpenseRequestMapper expenseRequestMapper, QuotationMapper quotationMapper,
                                       AttendanceMonthMapper attendanceMonthMapper,
                                       AcceptanceMapper acceptanceMapper, LeaveRequestMapper leaveRequestMapper,
                                       AllocationPlanMapper allocationPlanMapper,
                                       EngineerChangeRequestMapper changeRequestMapper) {
        this.contractMapper = contractMapper;
        this.engineerMapper = engineerMapper;
        this.customerMapper = customerMapper;
        this.invoiceMapper = invoiceMapper;
        this.bpPaymentMapper = bpPaymentMapper;
        this.workRecordMapper = workRecordMapper;
        this.expenseRequestMapper = expenseRequestMapper;
        this.quotationMapper = quotationMapper;
        this.attendanceMonthMapper = attendanceMonthMapper;
        this.acceptanceMapper = acceptanceMapper;
        this.leaveRequestMapper = leaveRequestMapper;
        this.allocationPlanMapper = allocationPlanMapper;
        this.changeRequestMapper = changeRequestMapper;
    }

    /** 既存の直接テストconstructorを維持する（検収・休暇・配置・変更申請のmapper未配線slice）。 */
    public ApprovalTargetLabelResolver(ContractMapper contractMapper, EngineerMapper engineerMapper,
                                       CustomerMapper customerMapper, InvoiceMapper invoiceMapper,
                                       BpPaymentMapper bpPaymentMapper, WorkRecordMapper workRecordMapper,
                                       ExpenseRequestMapper expenseRequestMapper, QuotationMapper quotationMapper,
                                       AttendanceMonthMapper attendanceMonthMapper) {
        this(contractMapper, engineerMapper, customerMapper, invoiceMapper, bpPaymentMapper,
                workRecordMapper, expenseRequestMapper, quotationMapper, attendanceMonthMapper,
                null, null, null, null);
    }

    /**
     * 現在tenantの契約で終了日が無いか。旧い契約差分の読み替えで、終了申請が
     * 実際に終了日を書く場合だけ終了日を出すために使う（#615）。
     */
    public boolean contractEndDateMissing(Long contractId, String tenantId) {
        Contract contract = contractId == null ? null
                : contractMapper.selectByIdForTenant(contractId, tenantId);
        return contract != null && contract.getEndDate() == null;
    }

    /**
     * 現在tenantの契約の終了日。旧い契約差分の読み替えで、終了申請が終了日を
     * 短縮する場合（#768）に変更前として出す。契約が無い・終了日が無い場合は
     * {@code null}（区別は {@link #contractEndDateMissing}）。
     */
    public java.time.LocalDate contractEndDate(Long contractId, String tenantId) {
        Contract contract = contractId == null ? null
                : contractMapper.selectByIdForTenant(contractId, tenantId);
        return contract == null ? null : contract.getEndDate();
    }

    /**
     * 休暇申請が現在の勤怠記録・承認済の月と競合している場合の理由key（#1134）。
     * 申請後に競合が生じた場合に承認画面で見せ、承認時の拒否理由と揃える。
     * 休暇以外の対象・競合なし・対象が引けない場合は {@code null}。
     */
    public String leaveAttendanceConflictKey(ApprovalRequest request, String tenantId) {
        if (request == null || !"LEAVE_REQUEST".equalsIgnoreCase(
                request.getTargetType() == null ? "" : request.getTargetType())
                || request.getTargetId() == null || leaveRequestMapper == null) {
            return null;
        }
        LeaveRequest leave = leaveRequestMapper.selectById(request.getTargetId());
        if (leave == null) {
            return null;
        }
        // tenant境界: 要員のtenantが現在tenantと違う休暇は出さない。
        Engineer engineer = engineerMapper == null ? null
                : engineerMapper.selectByIdForTenant(leave.getEngineerId(), tenantId);
        if (engineer == null) {
            return null;
        }
        return com.ses.service.leave.LeaveAttendanceConflict.conflictKey(
                leave, employeeAttendanceMapper, attendanceMonthMapper);
    }

    /** 表示名。解決できない対象は {@code null}。 */
    public String label(ApprovalRequest request, Map<String, Object> payload, String tenantId) {
        if (request == null || request.getTargetType() == null) {
            return null;
        }
        Long id = request.getTargetId();
        return switch (request.getTargetType().toUpperCase()) {
            case "CONTRACT" -> contract(id, payload, tenantId);
            case "INVOICE" -> invoice(id, payload, tenantId);
            case "BP_PAYMENT" -> bpPayment(id, tenantId);
            case "EXPENSE_REQUEST" -> expense(id, payload, tenantId);
            case "QUOTATION" -> quotation(id, tenantId);
            case "ATTENDANCE_MONTH" -> attendance(id, payload, tenantId);
            case "ACCEPTANCE" -> acceptance(id, payload, tenantId);
            case "LEAVE_REQUEST" -> leave(id, tenantId);
            case "ALLOCATION_PLAN" -> allocation(id, tenantId);
            case "CHANGE_REQUEST" -> changeRequest(id, tenantId);
            // 月次締めは対象行を持たず、申請の対象月そのものが対象。
            case "MONTHLY_CLOSING" -> blankToNull(ApprovalPayloads.displayText(payload, "month"));
            // 注文・ライフサイクル等は申請時payloadに番号／名称が残っている。
            default -> firstText(payload, "orderNo", "taskName", "expenseNo", "contractNo", "invoiceNo");
        };
    }

    private String contract(Long id, Map<String, Object> payload, String tenantId) {
        Contract contract = id == null ? null : contractMapper.selectByIdForTenant(id, tenantId);
        if (contract == null) {
            return blankToNull(ApprovalPayloads.displayText(payload, "contractNo"));
        }
        return join(contract.getContractNo(), engineerName(contract.getEngineerId(), tenantId),
                customerName(contract.getCustomerId(), tenantId));
    }

    private String invoice(Long id, Map<String, Object> payload, String tenantId) {
        Invoice invoice = id == null ? null : invoiceMapper.selectById(id);
        Customer customer = invoice == null ? null
                : customer(invoice.getCustomerId(), tenantId);
        if (invoice == null || customer == null) {
            return join(ApprovalPayloads.displayText(payload, "invoiceNo"),
                    ApprovalPayloads.displayText(payload, "billingMonth"));
        }
        return join(invoice.getInvoiceNo(), customer.getCompanyName(), invoice.getBillingMonth());
    }

    private String bpPayment(Long id, String tenantId) {
        BpPayment payment = id == null ? null : bpPaymentMapper.selectByIdForTenant(id, tenantId);
        if (payment == null) {
            return null;
        }
        WorkRecord record = payment.getWorkRecordId() == null ? null
                : workRecordMapper.selectByIdForTenant(payment.getWorkRecordId(), tenantId);
        String payee = payment.getPayeeCompanyName() != null && !payment.getPayeeCompanyName().isBlank()
                ? payment.getPayeeCompanyName() : payment.getBpCompanyNameSnapshot();
        // 同じ支払先・同じ月の支払が複数あるため、契約番号と要員名まで出して区別する（#617）。
        Contract contract = record == null || record.getContractId() == null ? null
                : contractMapper.selectByIdForTenant(record.getContractId(), tenantId);
        return join(payee, contract == null ? null : contract.getContractNo(),
                contract == null ? null : engineerName(contract.getEngineerId(), tenantId),
                record == null ? null : record.getWorkMonth());
    }

    /** 検収はtenant列を持たないため、契約ownershipを確認できた場合だけ名前を出す。 */
    private String acceptance(Long id, Map<String, Object> payload, String tenantId) {
        Acceptance acceptance = id == null || acceptanceMapper == null ? null
                : acceptanceMapper.selectById(id);
        Contract contract = acceptance == null || acceptance.getContractId() == null ? null
                : contractMapper.selectByIdForTenant(acceptance.getContractId(), tenantId);
        if (contract == null) {
            return blankToNull(ApprovalPayloads.displayText(payload, "workMonth"));
        }
        return join(contract.getContractNo(), engineerName(contract.getEngineerId(), tenantId),
                acceptance.getWorkMonth());
    }

    /** 休暇・配置・変更申請は要員ownershipを確認できた場合だけ名前と期間を出す。 */
    private String leave(Long id, String tenantId) {
        LeaveRequest leave = id == null || leaveRequestMapper == null ? null
                : leaveRequestMapper.selectById(id);
        String name = leave == null ? null : engineerName(leave.getEngineerId(), tenantId);
        return name == null ? null
                : join(name, leave.getLeaveType(), period(leave.getStartDate(), leave.getEndDate()));
    }

    private String allocation(Long id, String tenantId) {
        AllocationPlan plan = id == null || allocationPlanMapper == null ? null
                : allocationPlanMapper.selectById(id);
        String name = plan == null ? null : engineerName(plan.getEngineerId(), tenantId);
        if (name == null) {
            return null;
        }
        Contract contract = plan.getSourceContractId() == null ? null
                : contractMapper.selectByIdForTenant(plan.getSourceContractId(), tenantId);
        return join(name, contract == null ? null : contract.getContractNo(),
                period(plan.getStartDate(), plan.getEndDate()),
                plan.getAllocationPercent() == null ? null
                        : plan.getAllocationPercent().stripTrailingZeros().toPlainString() + "%");
    }

    private String changeRequest(Long id, String tenantId) {
        EngineerChangeRequest change = id == null || changeRequestMapper == null ? null
                : changeRequestMapper.selectById(id);
        String name = change == null ? null : engineerName(change.getEngineerId(), tenantId);
        if (name == null) {
            return null;
        }
        String kind = switch (change.getRequestType() == null ? "" : change.getRequestType()) {
            case "skill.change" -> "スキル";
            case "career.change" -> "職務経歴";
            case "profile.change" -> "プロフィール";
            default -> null;
        };
        return join(name, kind);
    }

    private String period(LocalDate start, LocalDate end) {
        if (start == null) {
            return end == null ? null : "〜" + end;
        }
        return start + "〜" + (end == null ? "" : end.toString());
    }

    private String expense(Long id, Map<String, Object> payload, String tenantId) {
        ExpenseRequest expense = id == null ? null : expenseRequestMapper.selectByIdForTenant(id, tenantId);
        if (expense == null) {
            return blankToNull(ApprovalPayloads.displayText(payload, "expenseNo"));
        }
        return join(expense.getExpenseNo(), engineerName(expense.getEngineerId(), tenantId));
    }

    private String quotation(Long id, String tenantId) {
        Quotation quotation = id == null ? null : quotationMapper.selectById(id);
        if (quotation == null || customer(quotation.getCustomerId(), tenantId) == null) {
            return null;
        }
        return join(quotation.getQuotationNo(), quotation.getTitle(),
                engineerName(quotation.getEngineerId(), tenantId));
    }

    private String attendance(Long id, Map<String, Object> payload, String tenantId) {
        AttendanceMonth month = id == null ? null : attendanceMonthMapper.selectById(id);
        String name = month == null ? null : engineerName(month.getEngineerId(), tenantId);
        if (month == null || name == null) {
            return blankToNull(monthText(ApprovalPayloads.displayText(payload, "workMonth")));
        }
        return join(name, month.getWorkMonth() == null ? null
                : YearMonth.from(month.getWorkMonth()).toString());
    }

    private String engineerName(Long engineerId, String tenantId) {
        Engineer engineer = engineerId == null ? null
                : engineerMapper.selectByIdForTenant(engineerId, tenantId);
        return engineer == null ? null : engineer.getFullName();
    }

    private Customer customer(Long customerId, String tenantId) {
        return customerId == null ? null : customerMapper.selectByIdForTenant(customerId, tenantId);
    }

    private String customerName(Long customerId, String tenantId) {
        Customer customer = customer(customerId, tenantId);
        return customer == null ? null : customer.getCompanyName();
    }

    /** {@code 2026-12-01} 形の対象月を {@code 2026-12} にする。 */
    private String monthText(String value) {
        return value.length() > 7 ? value.substring(0, 7) : value;
    }

    private String firstText(Map<String, Object> payload, String... keys) {
        for (String key : keys) {
            String value = ApprovalPayloads.displayText(payload, key);
            if (!value.isEmpty()) {
                return value;
            }
        }
        return null;
    }

    private String join(String... parts) {
        List<String> kept = new ArrayList<>();
        for (String part : parts) {
            if (part != null && !part.isBlank()) {
                kept.add(part.trim());
            }
        }
        return kept.isEmpty() ? null : String.join(" / ", kept);
    }

    private String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}
