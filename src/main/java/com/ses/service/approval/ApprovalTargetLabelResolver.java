package com.ses.service.approval;

import com.ses.entity.ApprovalRequest;
import com.ses.entity.AttendanceMonth;
import com.ses.entity.BpPayment;
import com.ses.entity.Contract;
import com.ses.entity.Customer;
import com.ses.entity.Engineer;
import com.ses.entity.ExpenseRequest;
import com.ses.entity.Invoice;
import com.ses.entity.Quotation;
import com.ses.entity.WorkRecord;
import com.ses.mapper.AttendanceMonthMapper;
import com.ses.mapper.BpPaymentMapper;
import com.ses.mapper.ContractMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExpenseRequestMapper;
import com.ses.mapper.InvoiceMapper;
import com.ses.mapper.QuotationMapper;
import com.ses.mapper.WorkRecordMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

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
@RequiredArgsConstructor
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
        return join(payee, record == null ? null : record.getWorkMonth());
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
