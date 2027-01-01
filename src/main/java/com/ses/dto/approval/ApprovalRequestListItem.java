package com.ses.dto.approval;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/**
 * 承認inbox/申請一覧の公開用行。
 * {@code requestTypeLabel} は申請種別の日本語表示名（締め／締め解除、稼動開始／解約を区別する）、
 * {@code targetLabel} は契約番号・要員名などの対象表示名（解決できない場合はnull）。#617
 * {@code applicantName} は申請者の氏名（他組織・無効・退社者でも出す。#769）。
 * {@code currentApproverNames} は現在の段の承認者氏名、{@code myTurn} は閲覧者が
 * 今処理できるか（#1139。管理者の全体表示でも自分の番か見分けられるようにする）。
 * {@code myTurnAsDelegate} は、本人が承認者ではなく代理として処理できる場合だけ true（#1769）。
 */
public record ApprovalRequestListItem(Long id, String requestNo, String requestType,
                                      String targetType, Long targetId, Long applicantId,
                                      BigDecimal amountSnapshot, String status, Integer currentStep,
                                      LocalDateTime requestedAt, LocalDateTime finalizedAt,
                                      String targetUrl, String requestTypeLabel, String targetLabel, String applicantName,
                                      java.util.List<String> currentApproverNames, boolean myTurn,
                                      boolean myTurnAsDelegate,
                                      Long proxyApplicantId, String proxyApplicantName) {
    /** 代行者欄追加前の組み立て互換（#1757）。 */
    public ApprovalRequestListItem(Long id, String requestNo, String requestType,
                                   String targetType, Long targetId, Long applicantId,
                                   java.math.BigDecimal amountSnapshot, String status,
                                   Integer currentStep, java.time.LocalDateTime requestedAt,
                                   java.time.LocalDateTime finalizedAt, String targetUrl,
                                   String requestTypeLabel, String targetLabel, String applicantName,
                                   java.util.List<String> currentApproverNames, boolean myTurn,
                                   boolean myTurnAsDelegate) {
        this(id, requestNo, requestType, targetType, targetId, applicantId, amountSnapshot, status,
                currentStep, requestedAt, finalizedAt, targetUrl, requestTypeLabel, targetLabel,
                applicantName, currentApproverNames, myTurn, myTurnAsDelegate, null, null);
    }
}
