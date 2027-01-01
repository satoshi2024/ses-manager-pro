package com.ses.service.approval;

import java.math.BigDecimal;
import java.util.Map;

/**
 * 承認申請の生成コマンド。F2の各対象adapterが{@code snapshot()}/{@code validateBeforeRequest()}で
 * 組み立てて{@link ApprovalEngineService#request(ApprovalRequestCommand)}へ渡す想定。
 * F1では汎用API（{@code POST /api/approval/requests}）が直接このコマンドを受け取る。
 *
 * <p>{@code proxyApplicantId} は代行申請（#1757）の代行者。申請者（{@code applicantId}）は
 * 対象者本人とし、代行者は履歴に残したうえで承認候補から除外され、自己承認できない。
 * 本人申請では null。
 */
public record ApprovalRequestCommand(
        String requestType,
        String targetType,
        Long targetId,
        Long targetVersion,
        Long applicantId,
        Long organizationId,
        BigDecimal amountSnapshot,
        Map<String, Object> payload,
        Map<String, Object> diff,
        String idempotencyKey,
        Long proxyApplicantId
) {
    /** 代行なし（本人申請）の従来の組み立て互換。 */
    public ApprovalRequestCommand(String requestType, String targetType, Long targetId,
                                  Long targetVersion, Long applicantId, Long organizationId,
                                  BigDecimal amountSnapshot, Map<String, Object> payload,
                                  Map<String, Object> diff, String idempotencyKey) {
        this(requestType, targetType, targetId, targetVersion, applicantId, organizationId,
                amountSnapshot, payload, diff, idempotencyKey, null);
    }
}
