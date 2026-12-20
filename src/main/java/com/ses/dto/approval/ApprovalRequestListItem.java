package com.ses.dto.approval;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 承認inbox/申請一覧の公開用行。
 * {@code requestTypeLabel} は申請種別の日本語表示名（締め／締め解除、稼動開始／解約を区別する）、
 * {@code targetLabel} は契約番号・要員名などの対象表示名（解決できない場合はnull）。#617
 * {@code applicantName} は申請者の氏名（他組織・無効・退社者でも出す。#769）。
 */
public record ApprovalRequestListItem(Long id, String requestNo, String requestType,
                                      String targetType, Long targetId, Long applicantId,
                                      BigDecimal amountSnapshot, String status, Integer currentStep,
                                      LocalDateTime requestedAt, LocalDateTime finalizedAt,
                                      String targetUrl, String requestTypeLabel, String targetLabel, String applicantName) {
}
