package com.ses.privacy.production.retention.hold;

/**
 * hold 開始の結果（Journal の ACK を取り、projection を書いた後だけ返す）。
 *
 * @param holdId          hold ID
 * @param targetType      対象種別
 * @param status          {@code ACTIVE}
 * @param journalRevision Journal 上の revision
 * @param additionalHoldIds 同じ要求で開始した追加の DATA_ELEMENT hold の ID（#394。無ければ空）
 */
public record PrivacyHoldStartResult(String holdId, String targetType, String status, long journalRevision,
                                     java.util.List<String> additionalHoldIds) {

    public PrivacyHoldStartResult(String holdId, String targetType, String status, long journalRevision) {
        this(holdId, targetType, status, journalRevision, java.util.List.of());
    }
}
