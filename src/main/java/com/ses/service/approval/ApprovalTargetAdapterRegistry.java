package com.ses.service.approval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityUtils;
import com.ses.entity.ApprovalRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;

/** 画面/APIからadapterを経由してengineへ申請する統合入口。 */
@Service
@RequiredArgsConstructor
public class ApprovalTargetAdapterRegistry {
    private final List<ApprovalTargetAdapter> adapters;
    private final ApprovalEngineService engine;
    private final ObjectMapper objectMapper;

    // snapshot で取った対象行ロック（見積等）を申請 insert の commit まで保持するため
    // snapshot〜engine.request を同一transactionにする（#325 review）。
    // 呼出元が既にtransaction内なら参加するだけなので既存経路の原子性は変わらない。
    @Transactional(rollbackFor = Exception.class)
    public ApprovalRequest request(String requestType, String targetType, Long targetId,
                                   Map<String, Object> command) {
        return request(requestType, targetType, targetId, command, SecurityUtils.currentUserId());
    }

    /**
     * 申請者を明示指定するoverload（portal等、内部ログインuser以外が申請する場合）。
     * 申請者は内部sys_userでなければならない（承認routeの解決・承認者通知に使用される）。
     */
    @Transactional(rollbackFor = Exception.class)
    public ApprovalRequest request(String requestType, String targetType, Long targetId,
                                   Map<String, Object> command, Long applicantId) {
        return request(requestType, targetType, targetId, command, applicantId, null);
    }

    /** 代行申請（#1757）: 申請者は対象者本人、代行者は履歴と自己承認禁止のために別に渡す。 */
    @Transactional(rollbackFor = Exception.class)
    public ApprovalRequest request(String requestType, String targetType, Long targetId,
                                   Map<String, Object> command, Long applicantId,
                                   Long proxyApplicantId) {
        ApprovalTargetAdapter adapter = adapters.stream()
                .filter(a -> a.supportedRequestTypes().contains(requestType))
                .findFirst()
                .orElseThrow(() -> BusinessException.of(400, "error.approval.targetUnsupported"));
        ApprovalSnapshot snapshot = adapter.snapshot(targetId, command == null ? Map.of() : command);
        adapter.validateBeforeRequest(snapshot);
        String idempotencyKey = key(requestType, targetType, targetId, command);
        return engine.request(new ApprovalRequestCommand(requestType, targetType, targetId,
                snapshot.targetVersion(), applicantId, snapshot.organizationId(),
                snapshot.amountSnapshot(), snapshot.payload(), snapshot.diff(), idempotencyKey, proxyApplicantId));
    }

    private String key(String requestType, String targetType, Long targetId, Map<String, Object> command) {
        try {
            String raw = requestType + "|" + targetType + "|" + targetId + "|"
                    + objectMapper.writeValueAsString(command == null ? Map.of() : command);
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(raw.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder("approval-");
            for (byte b : digest) out.append(String.format("%02x", b));
            return out.toString();
        } catch (Exception e) {
            throw new IllegalStateException("承認申請の冪等キー生成に失敗しました", e);
        }
    }
}
