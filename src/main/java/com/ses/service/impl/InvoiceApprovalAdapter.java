package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.Invoice;
import com.ses.mapper.InvoiceMapper;
import com.ses.service.InvoiceService;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/** 請求送付/取消を承認engineへ接続するadapter。 */
@Component
public class InvoiceApprovalAdapter implements ApprovalTargetAdapter {
    private final InvoiceMapper mapper;
    private final InvoiceService service;
    private final ObjectMapper objectMapper;
    private final ApprovalOrganizationResolver organizationResolver;

    /**
     * 承認完了後の顧客送付（#1126）。既存のコンストラクタ互換のため任意注入とし、
     * Spring配線時は必ず入る。未配線の単体テストsliceでは送付を行わない。
     */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.invoice.InvoiceDeliveryDispatcher deliveryDispatcher;

    public InvoiceApprovalAdapter(InvoiceMapper mapper, InvoiceService service, ObjectMapper objectMapper,
                                  ApprovalOrganizationResolver organizationResolver) {
        this.mapper = mapper;
        this.service = service;
        this.objectMapper = objectMapper;
        this.organizationResolver = organizationResolver;
    }
    @Override public String requestType() { return "invoice.send"; }
    @Override public Set<String> supportedRequestTypes() { return Set.of("invoice.send", "invoice.void", "invoice.status"); }
    @Override public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        Invoice i = require(targetId);
        // 他法人請求書の承認申請作成（金額・番号の漏洩含む）を止める（#1537）。
        service.assertAccessibleLegalEntity(i.getId());
        String op = String.valueOf(command.getOrDefault("operation", "send"));
        // 取消（void）は論理削除で、変更後の状態を持たない。statusの既定値「送付済」を
        // そのまま差分へ出すと送付の申請に見えるため、操作で切り替える（#616）。
        boolean voiding = "void".equals(op);
        String requested = ApprovalPayloads.displayText(command, "status");
        String nextStatus = voiding ? "無効（取消）" : requested.isEmpty() ? "送付済" : requested;
        // 適用できない申請（送付済みの取消など）を受け付けると、承認の段階で必ず失敗する申請が残る（#1847）。
        // ApprovalSnapshot は対象IDを持たないため、validateBeforeRequest ではなくここで確かめる。
        service.validateApprovalRequest(i.getId(), op, voiding ? null : nextStatus);
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("operation", op); payload.put("status", voiding ? "" : nextStatus); payload.put("paidDate", command.getOrDefault("paidDate", ""));
        // 取消承認後は請求書が論理削除され引けないため、申請時の請求番号・対象月を残す（#617）。
        payload.put("invoiceNo", i.getInvoiceNo() == null ? "" : i.getInvoiceNo());
        payload.put("billingMonth", i.getBillingMonth() == null ? "" : i.getBillingMonth());
        Map<String, Object> diff = new java.util.LinkedHashMap<>();
        diff.put("status", ApprovalPayloads.diff("請求ステータス", i.getStatus(), nextStatus));
        return new ApprovalSnapshot(version(i.getVersion()), i.getTotal(), organizationResolver.forInvoice(i), payload, diff);
    }
    @Override
    public long currentVersion(Long targetId) {
        Invoice i = targetId == null ? null : mapper.selectByIdForUpdate(targetId);
        if (i == null) throw BusinessException.of(404, "error.scope.notFound");
        return version(i.getVersion());
    }
    /** 業務検査は対象IDが分かる snapshot で済ませている（#1847）。 */
    @Override public void validateBeforeRequest(ApprovalSnapshot snapshot) { }
    @Override public void applyApproved(ApprovalRequest request) {
        Map<String, Object> p = ApprovalPayloads.read(objectMapper, request.getPayloadJson());
        if ("void".equals(ApprovalPayloads.text(p, "operation"))) {
            service.voidInvoice(request.getTargetId());
            return;
        }
        String status = ApprovalPayloads.text(p, "status");
        service.changeStatus(request.getTargetId(), status, parseDate(ApprovalPayloads.text(p, "paidDate")));
        // #1126: 顧客へのメール送付は承認が完了し「送付済」へ遷移した後にだけ行う。
        // 申請時点（画面のボタン押下）では送らない。却下・取下げではここへ来ない。
        // EMAIL送付でPDF生成・宛先解決に失敗したら例外で承認適用ごと止める
        // （送付済なのにメールが無い／中身のないメール、のどちらも作らない）。
        if ("送付済".equals(status) && deliveryDispatcher != null) {
            Invoice invoice = require(request.getTargetId());
            deliveryDispatcher.dispatch(invoice.getId(), invoice.getCustomerId());
        }
    }
    private Invoice require(Long id) { Invoice i = id == null ? null : mapper.selectById(id); if (i == null) throw BusinessException.of(404, "error.scope.notFound"); return i; }
    private java.time.LocalDate parseDate(String v) { return v == null || v.isBlank() ? null : java.time.LocalDate.parse(v); }
    private long version(Integer version) { return version == null ? 0L : version.longValue(); }
}
