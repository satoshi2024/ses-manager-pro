package com.ses.privacy.production.retention.hold;

import com.ses.ops.cloudformation.CfnFixtures;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.core.env.StandardEnvironment;

import java.util.Map;

import static com.ses.ops.cloudformation.CfnFixtures.HOLD_JOURNAL;
import static com.ses.ops.cloudformation.CfnFixtures.steady;
import static com.ses.ops.cloudformation.CfnFixtures.with;
import static org.assertj.core.api.Assertions.assertThat;

/** CloudFormation（15-hold-journal と 30-app）が渡す保全の記録の DB の接続の設定が、app の接続の契約を満たすこと。 */
class CloudFormationPrivacyJournalTest {

    @Test
    void 保全の記録のDBへの接続の設定はappの契約を満たす() {
        StandardEnvironment environment = CfnFixtures.appEnvironment(with(steady(), HOLD_JOURNAL),
                Map.of("PRIVACY_JOURNAL_DATASOURCE_USERNAME", "ses_journal_appender", "PRIVACY_JOURNAL_DATASOURCE_PASSWORD", "A".repeat(48)));
        PrivacyJournalProperties properties = Binder.get(environment).bind("privacy.journal", PrivacyJournalProperties.class)
                .orElseGet(PrivacyJournalProperties::new);

        assertThat(PrivacyJournalConnections.contractViolations(properties)).isEmpty();
        assertThat(properties.getJournalId()).isEqualTo("ses-prod-journal");
        assertThat(properties.getDatasource().getUrl()).contains("/privacy_journal?sslMode=VERIFY_IDENTITY&trustCertificateKeyStoreUrl=");
        // 時刻帯を URL に書くと、app が拒む（検査が働いている）
        properties.getDatasource().setUrl(properties.getDatasource().getUrl() + "&serverTimezone=Asia/Tokyo");
        assertThat(PrivacyJournalConnections.contractViolations(properties)).isNotEmpty();
    }

    @Test
    void 保全の記録のDBを使わない時は設定を渡さない() {
        StandardEnvironment environment = CfnFixtures.appEnvironment(steady(), Map.of());
        assertThat(environment.getProperty("privacy.journal.datasource.url", "")).isEmpty();
        assertThat(environment.getProperty("privacy.journal.journal-id", "")).isEmpty();
    }
}
