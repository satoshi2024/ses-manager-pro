package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.Acceptance;
import com.ses.entity.ApprovalRequest;
import com.ses.mapper.AcceptanceMapper;
import com.ses.service.AcceptanceService;
import com.ses.service.approval.ApprovalOrganizationResolver;
import com.ses.service.approval.ApprovalPayloads;
import com.ses.service.approval.ApprovalSnapshot;
import com.ses.service.approval.ApprovalTargetAdapter;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Set;

/**
 * 検収取消を承認engineへ接続するadapter（order-acceptance-workflow design §4 / R3.4）。
 * 検収済work recordの再open/金額変更には検収取消承認を必要とする。
 */
@Component
public class AcceptanceApprovalAdapter implements ApprovalTargetAdapter {

    private final AcceptanceMapper mapper;
    private final AcceptanceService service;
    private final ObjectMapper objectMapper;
    private final ApprovalOrganizationResolver organizationResolver;

    /** 月次締めガード（#1144）。未配線の単体テストでは判定を省く（本番では配線される）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.MonthlyClosingService monthlyClosingService;

    public AcceptanceApprovalAdapter(AcceptanceMapper mapper, AcceptanceService service, ObjectMapper objectMapper,
                                     ApprovalOrganizationResolver organizationResolver) {
        this.mapper = mapper;
        this.service = service;
        this.objectMapper = objectMapper;
        this.organizationResolver = organizationResolver;
    }

    @Override
    public String requestType() {
        return "acceptance.cancel";
    }

    @Override
    public Set<String> supportedRequestTypes() {
        return Set.of("acceptance.cancel");
    }

    @Override
    public ApprovalSnapshot snapshot(Long targetId, Map<String, Object> command) {
        Acceptance acceptance = require(targetId);
        // 承認申請trust boundary（R09-P1-02）: 対象のDataScopeと状態（検収済のみ取消可能）を申請作成前に検証
        service.assertAllowedAcceptance(targetId);
        if (!"検収済".equals(acceptance.getStatus())) {
            throw BusinessException.of(409, "error.acceptance.statusTransitionInvalid",
                    acceptance.getStatus(), "取消");
        }
        // 承認時に初めて止まる申請を作らない（#1144）。承認適用
        // （AcceptanceServiceImpl.applyCancellation）と同じ順序・同じ理由で
        // 申請時点で止める: 請求書根拠 → 締め済み月。
        if (acceptance.getWorkRecordId() != null
                && mapper.countActiveInvoiceItemsByWorkRecordId(acceptance.getWorkRecordId()) > 0) {
            throw BusinessException.of(409, "error.acceptance.cancelBlockedByInvoice");
        }
        if (monthlyClosingService != null && acceptance.getWorkMonth() != null) {
            monthlyClosingService.assertOpenForUpdate(acceptance.getWorkMonth());
        }
        BigDecimal amount = acceptance.getAmountSnapshot() != null
                ? acceptance.getAmountSnapshot().abs() : BigDecimal.ZERO;
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("contractId", acceptance.getContractId());
        payload.put("workMonth", acceptance.getWorkMonth());
        payload.put("reason", command.getOrDefault("reason", ""));
        Map<String, Object> diff = new java.util.LinkedHashMap<>();
        diff.put("status", Map.of("label", "検収状態", "before",
                acceptance.getStatus() == null ? "" : acceptance.getStatus(), "after", "取消（差戻し）"));
        return new ApprovalSnapshot(version(acceptance.getVersion()), amount,
                organizationResolver.forAcceptance(acceptance), payload, diff);
    }

    @Override
    public long currentVersion(Long targetId) {
        return version(require(targetId).getVersion());
    }

    @Override
    public void validateBeforeRequest(ApprovalSnapshot snapshot) {
        // 状態・scopeは申請API側で担保する。
    }

    @Override
    public void applyApproved(ApprovalRequest request) {
        service.applyCancellation(request.getTargetId());
    }

    private Acceptance require(Long id) {
        Acceptance acceptance = id == null ? null : mapper.selectByIdForUpdate(id);
        if (acceptance == null) {
            throw BusinessException.of(404, "error.scope.notFound");
        }
        return acceptance;
    }

    private long version(Integer version) {
        return version == null ? 0L : version.longValue();
    }
}
