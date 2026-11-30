package com.ses.privacy.production.dsar;

import com.ses.config.feature.Feature;
import com.ses.featureenablement.FeatureEnablementTestSnapshots;
import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.EnablementState;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.privacy.production.PrivacyFeatureProperties;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 本人請求の設定の源（ENT-FE-C3）: DB の源は画面の設定だけを、property の源は {@code privacy.dsar.*} だけを読む。 */
class PrivacyDsarSettingSourceTest {

    private static final String RULE = "本人確認手順書 第3版";

    private final AtomicReference<FeatureEnablementSnapshot> snapshot = new AtomicReference<>();
    private final FeatureEnablementSnapshotHolder holder = mock(FeatureEnablementSnapshotHolder.class);
    private final PrivacyDsarSettingSource database = new PrivacyDsarSettingSource.Database(holder);

    PrivacyDsarSettingSourceTest() {
        when(holder.get()).thenAnswer(invocation -> snapshot.get());
    }

    @Test
    void DBの源は画面の設定を読み未設定と使えない値は未設定として扱う() {
        snapshot.set(snapshot(EnablementState.OPEN, "30", "12h", RULE));
        assertThat(database.current()).isEqualTo(new PrivacyDsarSettings(RULE, 30, Duration.ofHours(12)));

        snapshot.set(snapshot(EnablementState.OPEN, null, null, null));
        assertThat(database.current()).isEqualTo(PrivacyDsarSettings.NONE);
        snapshot.set(snapshot(EnablementState.OPEN, "0", "59m", "手順書 TBD"));
        assertThat(database.current()).isEqualTo(PrivacyDsarSettings.NONE);
        snapshot.set(null);
        assertThat(database.current()).isEqualTo(PrivacyDsarSettings.NONE);
    }

    @Test
    void 機能を閉じて開き直しても手順書の名称は変わらない() {
        snapshot.set(snapshot(EnablementState.OPEN, "30", "30", RULE));
        PrivacyDsarDecisions decisions = new PrivacyDsarDecisions(database, new PrivacyFeatureProperties());
        String opened = decisions.evaluate().identityRuleRef();
        snapshot.set(snapshot(EnablementState.MANUALLY_CLOSED, "30", "30", RULE));
        assertThat(decisions.evaluate().identityRuleRef()).isEqualTo(opened);
        snapshot.set(snapshot(EnablementState.AUTO_CLOSED, "30", "30", RULE));
        assertThat(decisions.evaluate().identityRuleRef()).isEqualTo(opened);
        snapshot.set(snapshot(EnablementState.OPEN, "30", "30", RULE));
        assertThat(decisions.evaluate().identityRuleRef()).isEqualTo(opened).isEqualTo(RULE);
    }

    @Test
    void 設定の変更は次の呼出しから効く() {
        PrivacyDsarDecisions decisions = new PrivacyDsarDecisions(database, new PrivacyFeatureProperties());
        snapshot.set(snapshot(EnablementState.OPEN, "30", "30", RULE));
        assertThat(decisions.evaluate().dueDays()).isEqualTo(30);
        assertThat(decisions.packageMaxAge()).isEqualTo(Duration.ofDays(30));
        snapshot.set(snapshot(EnablementState.OPEN, "14", "12h", RULE));
        assertThat(decisions.evaluate().dueDays()).isEqualTo(14);
        assertThat(decisions.packageMaxAge()).isEqualTo(Duration.ofHours(12));
    }

    @Test
    void 手順書が未設定なら前提を満たさず日数も使わない() {
        PrivacyDsarDecisions decisions = new PrivacyDsarDecisions(database, new PrivacyFeatureProperties());
        snapshot.set(snapshot(EnablementState.OPEN, "30", "30", null));
        assertThat(decisions.evaluate().ready()).isFalse();
        assertThat(decisions.evaluate().missing()).containsExactly(PrivacyDsarDecisions.REASON_IDENTITY_RULE);
        assertThat(decisions.evaluate().dueDays()).isNull();
        assertThat(new PrivacyDsarDecisions(null, null).evaluate().ready()).isFalse();
        assertThat(new PrivacyDsarDecisions(null, null).packageMaxAge()).isNull();
    }

    @Test
    void 開放の条件は渡されたsnapshotの値で判定する() {
        snapshot.set(snapshot(EnablementState.OPEN, "30", "30", RULE));
        assertThat(database.fromSnapshot(snapshot(EnablementState.CLOSED, "7", "1", "手順書の改訂 第4版")))
                .isEqualTo(new PrivacyDsarSettings("手順書の改訂 第4版", 7, Duration.ofDays(1)));
        assertThat(database.fromSnapshot(null)).isEqualTo(PrivacyDsarSettings.NONE);
    }

    @Test
    void propertyの源はsnapshotを見ずに配備の設定を返す() {
        PrivacyFeatureProperties features = new PrivacyFeatureProperties();
        PrivacyDsarSettingSource property = new PrivacyDsarSettingSource.Property(features);
        assertThat(property.current()).isEqualTo(PrivacyDsarSettings.NONE);
        features.getDsar().setDueDays(20);
        features.getDsar().setPackageMaxAge(Duration.ofDays(10));
        features.getDsar().setIdentityRuleRef(RULE);
        assertThat(property.current()).isEqualTo(new PrivacyDsarSettings(RULE, 20, Duration.ofDays(10)));
        assertThat(property.fromSnapshot(snapshot(EnablementState.OPEN, "7", "1", "別の手順書 第1版")))
                .isEqualTo(property.current());
        assertThat(new PrivacyDsarSettingSource.Property(null).current()).isEqualTo(PrivacyDsarSettings.NONE);
    }

    /** prod（DB の源）では、配備の設定の値を読まない（開閉の源と設定の源が食い違わない）。 */
    @Test
    void 源の選択は開放状態の源と同じ() {
        PrivacyDsarSettingSourceConfiguration configuration = new PrivacyDsarSettingSourceConfiguration();
        PrivacyFeatureProperties features = new PrivacyFeatureProperties();
        features.getDsar().setDueDays(20);
        PrivacyDsarSettingSource.Property property = configuration.propertyPrivacyDsarSettingSource(features);
        @SuppressWarnings("unchecked")
        ObjectProvider<FeatureEnablementSnapshotHolder> holders = mock(ObjectProvider.class);
        when(holders.getObject()).thenReturn(holder);
        FeatureEnablementProperties databaseSource = new FeatureEnablementProperties();
        databaseSource.setSource(FeatureEnablementProperties.Source.DATABASE);
        snapshot.set(snapshot(EnablementState.CLOSED, null, null, null));
        assertThat(configuration.privacyDsarSettingSource(databaseSource, property, holders).current().dueDays()).isNull();
        FeatureEnablementProperties propertySource = new FeatureEnablementProperties();
        propertySource.setSource(FeatureEnablementProperties.Source.PROPERTIES);
        assertThat(configuration.privacyDsarSettingSource(propertySource, property, holders)).isSameAs(property);
        assertThat(configuration.privacyDsarSettingSource(null, property, holders)).isSameAs(property);
    }

    private static FeatureEnablementSnapshot snapshot(EnablementState state, String dueDays, String maxAge, String rule) {
        FeatureEnablementTestSnapshots.Builder builder = FeatureEnablementTestSnapshots
                .builder(Instant.parse("2026-11-28T00:00:00Z")).unit(Feature.NF07_DSAR, state, LocalDate.MAX, null);
        if (dueDays != null) {
            builder.setting(FeatureEnablementCatalog.SETTING_NF07_DUE_DAYS, dueDays);
        }
        if (maxAge != null) {
            builder.setting(FeatureEnablementCatalog.SETTING_NF07_PACKAGE_MAX_AGE, maxAge);
        }
        if (rule != null) {
            builder.setting(FeatureEnablementCatalog.SETTING_NF07_IDENTITY_RULE, rule);
        }
        return builder.build();
    }
}
