package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.ApprovalRequest;
import com.ses.entity.BpPayment;
import com.ses.mapper.BpPaymentMapper;
import com.ses.service.InvoiceService;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.Set;

/** BP支払確定を承認engineへ接続するadapter。 */
@Component
public class BpPaymentApprovalAdapter implements ApprovalTargetAdapter {
    private final BpPaymentMapper mapper;
    private final InvoiceService service;
    private final ObjectMapper objectMapper;
    private final ApprovalOrganizationResolver organizationResolver;
    /** 共通Clock Bean（Asia/Tokyo）。未来の支払日を申請時点で拒否するため（#623）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private java.time.Clock clock;
    /** 日次行の未来日判定用（#887）。未配線の単体テストでは判定を省く（本番では配線される）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.WorkRecordDailyMapper workRecordDailyMapper;
    /** 月次締めガード（#1144）。未配線の単体テストでは判定を省く（本番では配線される）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.MonthlyClosingService monthlyClosingService;
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.mapper.WorkRecordMapper workRecordMapper;

    public BpPaymentApprovalAdapter(BpPaymentMapper mapper, InvoiceService service, ObjectMapper objectMapper,
                                    ApprovalOrganizationResolver organizationResolver) {
        this.mapper = mapper;
        this.service = service;
        this.objectMapper = objectMapper;
        this.organizationResolver = organizationResolver;
    }
    @Override public String requestType() { return "bp_payment.confirm"; }
    @Override public Set<String> supportedRequestTypes() { return Set.of("bp_payment.confirm"); }
    @Override public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        BpPayment p = require(targetId);
        // 締め済み月の支払状態変更は申請時点で止める（#1144）。承認適用
        // （InvoiceServiceImpl.changeBpPaymentStatus）と同じ標準文言にする。
        if (monthlyClosingService != null && workRecordMapper != null && p.getWorkRecordId() != null) {
            com.ses.entity.WorkRecord workRecord = workRecordMapper.selectByIdForTenant(
                    p.getWorkRecordId(),
                    com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext());
            if (workRecord != null && workRecord.getWorkMonth() != null) {
                monthlyClosingService.assertOpenForUpdate(workRecord.getWorkMonth());
            }
        }
        String requested = ApprovalPayloads.displayText(command, "status");
        String nextStatus = requested.isEmpty() ? "支払済" : requested;
        // 未来日行を含む既存確定実績の支払済化は、承認を待たず申請時点で拒否する（#887）。
        // 適用時にもservice側で再検証する。既に支払済への再申請（無操作）と未払戻しは妨げない。
        if ("支払済".equals(nextStatus) && !"支払済".equals(p.getStatus())) {
            InvoiceServiceImpl.assertNoFutureDailyRows(workRecordDailyMapper, p.getWorkRecordId(),
                    com.ses.common.util.DateUtils.currentDate(clock));
        }
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("status", nextStatus);
        payload.put("paidDate", command.getOrDefault("paidDate", ""));
        if (command.get("bankAccountId") != null) {
            payload.put("bankAccountId", command.get("bankAccountId"));
        }
        if (command.get("bankTransferFee") != null) {
            payload.put("bankTransferFee", command.get("bankTransferFee"));
        }
        Map<String, Object> diff = new java.util.LinkedHashMap<>();
        diff.put("status", ApprovalPayloads.diff("BP支払ステータス", p.getStatus(), nextStatus));
        // 申請者が入れた支払日を差分へ出す（#615）。未指定の支払済は承認日が入り、
        // 未払へ戻すと支払日は消える（InvoiceServiceImpl.changeBpPaymentStatus）。
        String paidDate = ApprovalPayloads.displayText(command, "paidDate");
        String beforePaidDate = p.getPaidDate() == null ? "" : p.getPaidDate().toString();
        if ("支払済".equals(nextStatus)) {
            diff.put("paidDate", ApprovalPayloads.diff("支払日", beforePaidDate,
                    paidDate.isEmpty() ? ApprovalPayloads.UNSPECIFIED_APPROVAL_DATE : paidDate));
        } else if (!beforePaidDate.isEmpty()) {
            diff.put("paidDate", ApprovalPayloads.diff("支払日", beforePaidDate, ""));
        }
        return new ApprovalSnapshot(version(p.getVersion()), p.getAmount(), organizationResolver.forBpPayment(p), payload, diff);
    }
    @Override
    public long currentVersion(Long targetId) {
        BpPayment p = targetId == null ? null : mapper.selectByIdForUpdate(targetId);
        if (p == null) throw BusinessException.of(404, "error.scope.notFound");
        return version(p.getVersion());
    }
    @Override public void validateBeforeRequest(ApprovalSnapshot snapshot) {
        // 承認が終わるまで待たず、未来の支払日は申請時点で拒否する（#623）。適用時にもservice側で再検証する。
        if (snapshot == null || snapshot.payload() == null) return;
        Object status = snapshot.payload().get("status");
        Object paidDate = snapshot.payload().get("paidDate");
        if ("支払済".equals(status) && paidDate != null && !String.valueOf(paidDate).isBlank()) {
            com.ses.common.util.DateUtils.assertDateNotFuture(
                    java.time.LocalDate.parse(String.valueOf(paidDate)),
                    com.ses.common.util.DateUtils.currentDate(clock), "error.bpPayment.paidDateFuture");
        }
    }
    @Override public void applyApproved(ApprovalRequest request) {
        Map<String, Object> p = ApprovalPayloads.read(objectMapper, request.getPayloadJson());
        Long bankAccountId = parseLong(p.get("bankAccountId"));
        java.math.BigDecimal fee = parseBigDecimal(p.get("bankTransferFee"));
        service.changeBpPaymentStatus(request.getTargetId(), ApprovalPayloads.text(p, "status"),
                parseDate(ApprovalPayloads.text(p, "paidDate")), bankAccountId, fee);
    }
    private Long parseLong(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return Long.valueOf(String.valueOf(v).trim());
    }
    private java.math.BigDecimal parseBigDecimal(Object v) {
        if (v == null || String.valueOf(v).isBlank()) return null;
        return new java.math.BigDecimal(String.valueOf(v).trim());
    }
    private BpPayment require(Long id) { BpPayment p = id == null ? null : mapper.selectById(id); if (p == null) throw BusinessException.of(404, "error.scope.notFound"); return p; }
    private java.time.LocalDate parseDate(String v) { return v == null || v.isBlank() ? null : java.time.LocalDate.parse(v); }
    private long version(Integer version) { return version == null ? 0L : version.longValue(); }
}
