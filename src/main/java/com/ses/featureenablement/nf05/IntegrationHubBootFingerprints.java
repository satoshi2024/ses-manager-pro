package com.ses.featureenablement.nf05;

import com.ses.config.feature.Feature;
import com.ses.config.integrationhub.IntegrationHubEnablementDecision;
import com.ses.config.integrationhub.IntegrationHubStoredFingerprints;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import org.springframework.core.env.Environment;

/**
 * この process が起動の時に開いた接続の内容（指紋）と、今の開放状態の指紋の照合（ENT-FE-C2b の P3-9）。
 *
 * <p>起動の時に開いた process（起動の前の読取りの結果が {@code OPENED}）は、起動の時の指紋の内容で動いている。起動の後に管理者が閉じて別の
 * 内容で開き直すと、開放状態の行の指紋が変わる。この process は新しい内容で動いていないため、<b>この process だけ</b>を閉じる
 * （{@link IntegrationHubBootConditions}）。新しい内容で起動した他の process は開いたままにし、旧い process の評価で開放状態を閉じない
 * （{@link IntegrationHubEnablementConditions}）。</p>
 */
final class IntegrationHubBootFingerprints {

    private IntegrationHubBootFingerprints() {
    }

    /**
     * この process の起動の時の指紋と、開いている開放状態の指紋が違うか。起動の時に開いていない process・開いていない開放状態・
     * property の源（起動の前の読取りの結果が無い）は false（それぞれの規則で判定する）。
     */
    static boolean superseded(Environment environment, Feature feature, FeatureEnablementSnapshot.UnitView unit) {
        if (environment == null || unit == null || !unit.state().openLike()) {
            return false;
        }
        String direction = feature == Feature.NF05_INBOUND ? "inbound" : "outbound";
        if (!IntegrationHubEnablementDecision.RESULT_OPENED.equals(environment.getProperty(
                IntegrationHubStoredFingerprints.BOOT_PREFIX + direction + ".result"))) {
            return false;
        }
        IntegrationHubStoredFingerprints boot = IntegrationHubStoredFingerprints.fromBootProperties(environment);
        return !(feature == Feature.NF05_INBOUND ? boot.inbound() : boot.outbound()).equals(
                IntegrationHubStoredFingerprints.Fingerprint.stored(unit.configFingerprintFormat(), unit.configFingerprint()));
    }
}
