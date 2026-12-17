package com.ses.privacy.foundation;

import java.time.Duration;

/**
 * hold 解除 proof の判定規則（NF07-REL）。解除の承認者規則（{@code privacy.hold.release.*}）と時計の許容ずれを、信頼できる設定から呼出しごとに渡す
 * （要求の本文からは受け取らない）。
 *
 * @param starterSeparationRequired hold の開始者が分かっているとき、発行者・承認者が開始者と別の主体であることを求めるか
 *                                  （既定 true）
 * @param rejectUnknownStarter      開始者が不明（{@link HoldReleaseBinding#UNKNOWN_STARTER}）の hold の解除を拒否するか
 *                                  （既定 true。false なら開始者との分離は判定しない）
 * @param notBeforeTolerance        claim の発行日時が検証時刻より未来であることを許す幅（{@code privacy.clock.max-skew}。
 *                                  期限の側には足さない）。null・負は 0
 * @param twoPersonRuleEnabled      要求者・発行者・承認者の分離（主体・authority・鍵の共有の拒否）を求めるか
 *                                  （{@code privacy.two-person-rule.enabled}。既定 false は同じ主体・同じ anchor
 *                                  （ISSUER と APPROVER の両方の役割）でよい。2026-12-17 の利用者決定）
 */
public record HoldReleaseRules(boolean starterSeparationRequired, boolean rejectUnknownStarter,
                               Duration notBeforeTolerance, boolean twoPersonRuleEnabled) {

    public HoldReleaseRules {
        if (notBeforeTolerance == null || notBeforeTolerance.isNegative()) {
            notBeforeTolerance = Duration.ZERO;
        }
    }

    /** 二人の確認を求める従来の規則（設定を渡さない生成向け。厳しい側）。 */
    public HoldReleaseRules(boolean starterSeparationRequired, boolean rejectUnknownStarter,
                            Duration notBeforeTolerance) {
        this(starterSeparationRequired, rejectUnknownStarter, notBeforeTolerance, true);
    }

    /** 最も厳しい規則（開始者と分離、不明は拒否、許容ずれ 0、二人の確認あり）。 */
    public static HoldReleaseRules strict() {
        return new HoldReleaseRules(true, true, Duration.ZERO, true);
    }
}
