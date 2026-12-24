package com.ses.dto.approval;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 承認申請の画面/export向け公開DTO。生のpayload/diff JSONを返さない。
 * {@code requestTypeLabel}／{@code targetLabel} は一覧と同じ申請種別・対象の表示名（#617）。
 * {@code applicantName} は申請者の氏名（他組織・無効・退社者でも出す。#769）。
 */
public record ApprovalRequestView(Long id, String requestNo, String requestType, String targetType,
                                  Long targetId, Long targetVersion, Long applicantId,
                                  Long organizationId, BigDecimal amountSnapshot, String status,
                                  Integer currentStep, LocalDateTime requestedAt,
                                  LocalDateTime finalizedAt, String targetUrl,
                                  List<ApprovalDiffItem> diff, List<ApprovalActionView> actions,
                                  Map<String, Object> payload, boolean canApprove,
                                  boolean canReject, boolean canReturn, boolean canWithdraw,
                                  boolean canResubmit, String requestTypeLabel, String targetLabel, String applicantName,
                                  java.util.List<String> currentApproverNames, boolean myTurn) {
}
