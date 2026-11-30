package com.ses.privacy.production.dsar;

import java.time.Duration;

/**
 * 本人請求（DSAR）の設定の値（1回の読取りの組）。{@link PrivacyDsarRules} に合わない値・未設定は null で、使う側は「設定が無い」として
 * 止める（既定の値を持たない）。
 *
 * @param identityRuleRef 本人確認の手順書の名称と版（本人確認の記録に残す）
 * @param dueDays         請求への回答の日数
 * @param packageMaxAge   開示する資料を保存する期間
 */
public record PrivacyDsarSettings(String identityRuleRef, Integer dueDays, Duration packageMaxAge) {

    /** 全て未設定。 */
    public static final PrivacyDsarSettings NONE = new PrivacyDsarSettings(null, null, null);

    public PrivacyDsarSettings {
        identityRuleRef = PrivacyDsarRules.identityRule(identityRuleRef);
        dueDays = PrivacyDsarRules.isValidDueDays(dueDays) ? dueDays : null;
        packageMaxAge = PrivacyDsarRules.isValidPackageMaxAge(packageMaxAge) ? packageMaxAge : null;
    }
}
