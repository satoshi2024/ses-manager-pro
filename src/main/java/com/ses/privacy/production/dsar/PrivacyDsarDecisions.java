package com.ses.privacy.production.dsar;

import com.ses.privacy.production.PrivacyFeatureProperties;

import java.time.Duration;
import java.util.List;

/**
 * 本人請求（DSAR）の前提になる設定（production-bridge-phased-plan.md §5.2 の「DSAR の本人確認記録以降」。ENT-FE-C3）。状態を持たず、
 * 呼出しごとに設定の源（{@link PrivacyDsarSettingSource}）から読む。
 *
 * <ul>
 *   <li>本人確認の手順書の名称と版: 無ければ本人確認以降へ進めない（{@code DECISION_UNKNOWN}、409）。受付（REQUESTED）と終了
 *       （BLOCKED / CANCELLED）は前提にしない。</li>
 *   <li>請求への回答の日数: 手順書の名称が設定されている時だけ使う。無ければ期限日を計算しない（既定の値を持たない。I-1）。</li>
 *   <li>開示する資料を保存する期間: 無ければ開示する資料の草案を作らない。</li>
 * </ul>
 * 3つの設定が揃わない間は機能を開けない（開放の条件。{@code PrivacyProductionConfigurationValidator}）。ここでの判定は、開いた後に値が
 * 使えなくなった場合の業務の側の止め方。
 */
public class PrivacyDsarDecisions {

    static final String REASON_IDENTITY_RULE = "identityRule";

    private final PrivacyDsarSettingSource settings;
    private final PrivacyFeatureProperties featureProperties;

    /**
     * @param settings          設定の源
     * @param featureProperties 期限の通知の日数（運用値。{@code privacy.dsar.deadline-warning-days}）
     */
    public PrivacyDsarDecisions(PrivacyDsarSettingSource settings, PrivacyFeatureProperties featureProperties) {
        this.settings = settings;
        this.featureProperties = featureProperties;
    }

    /** 現在の前提。 */
    public Readiness evaluate() {
        PrivacyDsarSettings current = current();
        boolean ready = current.identityRuleRef() != null;
        return new Readiness(ready, ready ? List.of() : List.of(REASON_IDENTITY_RULE), current.identityRuleRef(),
                ready ? current.dueDays() : null);
    }

    /** 期限の通知を出し始める日数（1〜90 に丸める）。 */
    public int deadlineWarningDays() {
        int configured = featureProperties == null || featureProperties.getDsar() == null
                ? PrivacyFeatureProperties.Dsar.DEFAULT_DEADLINE_WARNING_DAYS
                : featureProperties.getDsar().getDeadlineWarningDays();
        return Math.max(1, Math.min(PrivacyFeatureProperties.Dsar.MAX_DEADLINE_WARNING_DAYS, configured));
    }

    /** 開示する資料を保存する期間。未設定・範囲外は null で、その間は草案を作らない（§5.2 の「DSAR 草案 package」）。 */
    public Duration packageMaxAge() {
        return current().packageMaxAge();
    }

    private PrivacyDsarSettings current() {
        PrivacyDsarSettings current = settings == null ? null : settings.current();
        return current == null ? PrivacyDsarSettings.NONE : current;
    }

    /**
     * 前提の評価結果。
     *
     * @param ready           手順書の名称が設定されている
     * @param missing         欠けている設定の固定 code（{@code identityRule}）
     * @param identityRuleRef 本人確認の手順書の名称と版（本人確認に適用した基準として記録する。未設定なら null）
     * @param dueDays         回答の日数（{@code ready} でない・未設定・範囲外なら null）
     */
    public record Readiness(boolean ready, List<String> missing, String identityRuleRef, Integer dueDays) {
        public Readiness {
            missing = missing == null ? List.of() : List.copyOf(missing);
        }

        PrivacyDsarViews.Readiness toView() {
            return new PrivacyDsarViews.Readiness(ready, missing, dueDays != null, dueDays);
        }
    }
}
