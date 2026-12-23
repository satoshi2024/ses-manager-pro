package com.ses.privacy.production;

import com.ses.config.feature.FeatureSwitchProperties;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.ToString;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.util.function.BooleanSupplier;

/**
 * NF07 の公開スイッチ（{@code privacy.*}）。production-bridge-phased-plan.md §5.1。
 *
 * <p>既定はON（{@link FeatureSwitchProperties.Toggle} と同じ）。真偽値として解釈できない値（例: {@code ture}）はbind時に失敗し、アプリは起動しない
 * （{@link FeatureSwitchProperties} と同じ扱い）。{@code privacy.retention.enabled} は機能スイッチ
 * {@code Feature.NF07_RETENTION} の設定値でもあり、
 * {@link FeatureSwitchProperties#toggle} は本classの {@link #getRetention()} をそのまま返す
 * （{@code app.features.*} に別名は作らない）。
 *
 * <p>スイッチは公開可否であって権限ではない。ON でも {@code privacy.*} の action 権限（privacy-admin・role-admin の管理者）が別に要る。
 *
 * <p>{@code privacy.two-person-rule.enabled}（環境変数 {@code PRIVACY_TWO_PERSON_RULE_ENABLED}、既定 {@code false}）は
 * NF07 の業務の中の二人の確認（保存期間の規則の登録者と有効化者・envelope の申請者と承認者、保全の解除の
 * 要求者・発行者・承認者と開始者との分離）を求めるか（2026-12-17 の利用者決定で既定は 1 名で通る。
 * {@code true} にすると従来の別人が必要な規則に戻る）。本人請求（DSAR）の二人の確認には効かない。
 */
@Data
@Component
@ConfigurationProperties(prefix = "privacy")
public class PrivacyFeatureProperties {

    /** NF07 保持・保全（policy説明・catalog・hold）。 */
    private Retention retention = new Retention();

    /** NF07 の業務の中の二人の確認（既定は求めない。1 名で最後まで行える）。 */
    private TwoPersonRule twoPersonRule = new TwoPersonRule();

    /** 二人の確認を求めるか（判定のたびに読む supplier。設定が欠ければ厳しい側＝求める）。 */
    public BooleanSupplier twoPersonRuleEnabled() {
        return () -> twoPersonRule == null || twoPersonRule.isEnabled();
    }

    /** {@code privacy.retention.*}。 */
    @Data
    @EqualsAndHashCode(callSuper = true)
    @ToString(callSuper = true)
    public static class Retention extends FeatureSwitchProperties.Toggle {
    }

    /** {@code privacy.two-person-rule.*}。既定 {@code false}（{@link FeatureSwitchProperties.Toggle} の既定 ON とは逆）。 */
    @Data
    public static class TwoPersonRule {
        private boolean enabled = false;
    }
}
