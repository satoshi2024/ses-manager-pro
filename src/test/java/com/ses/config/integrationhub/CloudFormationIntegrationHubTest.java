package com.ses.config.integrationhub;

import com.ses.ops.cloudformation.CfnFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;

import java.security.SecureRandom;
import java.util.List;
import java.util.Map;

import static com.ses.ops.cloudformation.CfnFixtures.PARTNER_INBOUND;
import static com.ses.ops.cloudformation.CfnFixtures.PARTNER_OUTBOUND;
import static com.ses.ops.cloudformation.CfnFixtures.steady;
import static com.ses.ops.cloudformation.CfnFixtures.with;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * CloudFormation（30-app）が渡す外部システムの設定と、自動で作る鍵が、app が「機能の開放」の前と起動の時に行う検査
 * （{@link IntegrationHubProductionEnablementPolicy}）を満たすこと。残るのは、画面「機能の開放」で開く時に記録する接続の内容だけ。
 */
class CloudFormationIntegrationHubTest {

    /** 開く時に、画面「機能の開放」が記録する物（deploy の設定では満たせない）。 */
    private static final List<String> RECORDED_AT_OPENING = List.of("nf05.inbound.configFingerprint.missing", "nf05.outbound.configFingerprint.missing");

    @Test
    void 外部システムの設定と鍵はappの開放の検査を満たす() {
        StandardEnvironment environment = CfnFixtures.appEnvironment(with(with(steady(), PARTNER_INBOUND), PARTNER_OUTBOUND),
                CfnFixtures.generatedAppSecrets(new SecureRandom()));
        IntegrationHubExternalApiProperties properties = Binder.get(environment).bind("integration.hub", IntegrationHubExternalApiProperties.class)
                .orElseGet(IntegrationHubExternalApiProperties::new);

        List<String> codes = IntegrationHubProductionEnablementPolicy.violationList(properties, environment, true, true, null, new byte[]{1})
                .stream().map(IntegrationHubProductionEnablementPolicy.Violation::code).toList();
        assertThat(codes).containsExactlyInAnyOrderElementsOf(RECORDED_AT_OPENING);
        assertThat(properties.getPublicApi().getApproval().getAllowedClientCidrs()).containsExactly("203.0.113.64/28", "198.51.100.32/28");
        assertThat(properties.getSecurity().getTrustedProxies()).containsExactly("10.80.0.0/24", "10.80.1.0/24");
        assertThat(properties.getExternalTransport().getApproval().getAllowedDestinations()).containsExactly("api.partner.example.com:443", "hook.example.com:443");
        assertThat(properties.getProvider().getMode()).isEqualTo(IntegrationHubExternalApiProperties.ProviderMode.HTTPS);
    }

    @Test
    void 外部システムを使わない時は設定を渡さず閉じたままの検査も満たす() {
        StandardEnvironment environment = CfnFixtures.appEnvironment(steady(), Map.of());
        IntegrationHubExternalApiProperties properties = Binder.get(environment).bind("integration.hub", IntegrationHubExternalApiProperties.class)
                .orElseGet(IntegrationHubExternalApiProperties::new);

        assertThat(IntegrationHubProductionEnablementPolicy.violationList(properties, environment, false, false, null, null)).isEmpty();
        // 開こうとすると、鍵と範囲が無いことで止まる（使わない企業には、鍵も範囲も作らない）
        List<String> codes = IntegrationHubProductionEnablementPolicy.violationList(properties, environment, true, false, null, null)
                .stream().map(IntegrationHubProductionEnablementPolicy.Violation::code).toList();
        assertThat(codes).contains("nf05.credential.cryptoKey", "nf05.credential.pepper", "nf05.inbound.allowedClientCidrs.missing");
    }
}
