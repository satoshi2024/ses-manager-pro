package com.ses.privacy.production.retention.hold;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementTestSnapshots;
import com.ses.featureenablement.condition.FeatureEvaluationContext;
import com.ses.featureenablement.condition.FeatureOpeningInformation;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.PermissionGroupMapper;
import com.ses.mapper.UserPermissionGroupMapper;
import com.ses.privacy.production.PrivacyFeatureProperties;
import com.ses.privacy.production.PrivacyProductionConfigurationValidator;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.mock.env.MockEnvironment;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * ENT-FE-C3b（C3 の独立 review の P2-5）: 保全（hold）の解除で、発行者・承認者を開始者と別の人にする規則は、業務の中の人の分離なので、prod では
 * 配備の設定で緩められない（緩める値が来ても使わず、起動の時に値を出さない WARN を1行）。開始者が不明の時の扱いは配備の設定のまま残すが、
 * 緩めていることを起動の時の WARN と、保存期間（NF07_RETENTION）を開く確認画面に出す。prod 以外（dev・test）では従来どおり設定が効く。
 */
class PrivacyHoldReleaseRulesTest {

    private static final Instant NOW = Instant.parse("2026-11-28T00:00:00Z");

    @Test
    void prodでは開始者との分離を緩める設定を使わず値を出さないWARNを1行だけ出す() {
        for (String loosened : List.of("NOT_REQUIRED", "not_required", " NOT_REQUIRED ")) {
            List<PrivacyHoldDecisions> built = new ArrayList<>();
            List<ILoggingEvent> warnings = capture(() -> built.add(decisions("prod", loosened, "REJECT")));
            assertThat(built.get(0).releaseRules().starterSeparationRequired()).as(loosened).isTrue();
            assertThat(warnings).extracting(ILoggingEvent::getFormattedMessage).singleElement().satisfies(message -> assertThat(
                    message).contains("errorCode=PRIVACY_HOLD_STARTER_SEPARATION_IGNORED").doesNotContain(loosened.trim()));
        }
        List<ILoggingEvent> none = capture(() -> assertThat(decisions("prod", "REQUIRED", "REJECT").releaseRules()
                .starterSeparationRequired()).isTrue());
        assertThat(none).as("既定のままなら何も出さない").isEmpty();
    }

    @Test
    void prod以外では従来どおり設定が効く() {
        List<ILoggingEvent> warnings = capture(() -> {
            for (String profile : List.of("dev", "test")) {
                assertThat(decisions(profile, "NOT_REQUIRED", "ACCEPT").releaseRules().starterSeparationRequired()).as(profile)
                        .isFalse();
                assertThat(decisions(profile, "REQUIRED", "REJECT").releaseRules().starterSeparationRequired()).isTrue();
            }
        });
        assertThat(warnings).as("prod 以外では警告しない").isEmpty();
    }

    @Test
    void prodで開始者が不明の解除を認める設定は残すが起動の時に値を出さないWARNを出す() {
        List<PrivacyHoldDecisions> built = new ArrayList<>();
        List<ILoggingEvent> warnings = capture(() -> built.add(decisions("prod", "REQUIRED", "ACCEPT")));
        assertThat(built.get(0).releaseRules().rejectUnknownStarter()).isFalse();
        assertThat(built.get(0).releaseRules().starterSeparationRequired()).isTrue();
        assertThat(warnings).extracting(ILoggingEvent::getFormattedMessage).singleElement().satisfies(message -> assertThat(
                message).contains("errorCode=PRIVACY_HOLD_UNKNOWN_STARTER_ACCEPTED").doesNotContain("ACCEPT ")
                .doesNotContain("=ACCEPT"));
    }

    @Test
    void 保存期間を開く確認画面は開始者が不明の解除を認める設定を出し既定なら出さない() {
        assertThat(information(Feature.NF07_RETENTION, "ACCEPT")).contains("unknownStarterAccepted");
        assertThat(information(Feature.NF07_RETENTION, "REJECT")).doesNotContain("unknownStarterAccepted");
        assertThat(information(Feature.NF07_DSAR, "ACCEPT")).as("本人請求には保全の解除が無い")
                .doesNotContain("unknownStarterAccepted");
    }

    private static List<String> information(Feature feature, String unknownStarter) {
        PrivacyProductionConfigurationValidator validator = new PrivacyProductionConfigurationValidator(
                new PrivacyFeatureProperties(), new OidcSecurityProperties(), mock(PermissionGroupMapper.class),
                mock(UserPermissionGroupMapper.class), mock(IdentityProviderMapper.class), null);
        validator.setHoldDecisions(decisions("prod", "REQUIRED", unknownStarter));
        return validator.openingInformation(feature, new FeatureEvaluationContext("default", LocalDate.of(2026, 11, 28),
                        Clock.fixed(NOW, ZoneOffset.UTC), FeatureEnablementTestSnapshots.builder(NOW).build(),
                        FeatureEvaluationContext.Purpose.OPEN, EnumSet.of(feature), false))
                .stream().map(FeatureOpeningInformation::key).toList();
    }

    private static PrivacyHoldDecisions decisions(String profile, String starterSeparation, String unknownStarter) {
        PrivacyHoldProperties properties = new PrivacyHoldProperties();
        properties.getRelease().setStarterSeparation(starterSeparation);
        properties.getRelease().setUnknownStarter(unknownStarter);
        MockEnvironment environment = new MockEnvironment();
        environment.setActiveProfiles(profile);
        return new PrivacyHoldConfiguration().privacyHoldDecisions(properties, new PrivacyClockProperties(), environment);
    }

    private static List<ILoggingEvent> capture(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger("com.ses.privacy.production.retention.hold");
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().filter(event -> event.getLevel().isGreaterOrEqual(Level.WARN)).toList();
    }
}
