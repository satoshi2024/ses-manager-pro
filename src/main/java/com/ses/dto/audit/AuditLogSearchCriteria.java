package com.ses.dto.audit;

import java.time.LocalDateTime;

/**
 * 監査ログの検索条件（#1174）。
 *
 * <p>従来は実行者とメソッドだけで、1日1,000行以上たまるログから
 * 「いつ・どの契約を・だれが変えたか」を探せなかった。期間・URI部分一致・
 * 対象（referenceType/referenceId）・成功/失敗でも絞れるようにする。
 * 期間は {@code [from, toExclusive)} の半開区間（画面の日付入力は終日含むよう変換する）。
 *
 * @param result {@code SUCCESS} / {@code FAILURE} / null（すべて）
 */
public record AuditLogSearchCriteria(
        String username,
        String method,
        String uriKeyword,
        LocalDateTime from,
        LocalDateTime toExclusive,
        String referenceType,
        Long referenceId,
        String result) {

    public static final String RESULT_SUCCESS = "SUCCESS";
    public static final String RESULT_FAILURE = "FAILURE";

    public AuditLogSearchCriteria {
        username = blankToNull(username);
        method = blankToNull(method);
        uriKeyword = blankToNull(uriKeyword);
        referenceType = blankToNull(referenceType);
        result = blankToNull(result);
        if (result != null && !RESULT_SUCCESS.equals(result) && !RESULT_FAILURE.equals(result)) {
            throw com.ses.common.exception.BusinessException.of(400, "error.auditLog.resultInvalid");
        }
        if (from != null && toExclusive != null && !from.isBefore(toExclusive)) {
            throw com.ses.common.exception.BusinessException.of(400, "error.auditLog.periodInvalid");
        }
    }

    /** 従来条件（実行者・メソッド）だけの条件。 */
    public static AuditLogSearchCriteria of(String username, String method) {
        return new AuditLogSearchCriteria(username, method, null, null, null, null, null, null);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
