package com.ses.privacy.production.dsar;

import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.privacy.production.PrivacyFeatureProperties;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * 本人請求（DSAR）の設定の源の選択（ENT-FE-C3）。開放状態の源が {@code database} なら画面で変える設定から読む源、それ以外は property の源
 * （{@code FeatureEnablementStateSourceConfiguration} と同じ選び方。開閉と設定の源が食い違わない）。
 */
@Configuration
public class PrivacyDsarSettingSourceConfiguration {

    @Bean
    public PrivacyDsarSettingSource.Property propertyPrivacyDsarSettingSource(PrivacyFeatureProperties features) {
        return new PrivacyDsarSettingSource.Property(features);
    }

    @Bean
    @Primary
    public PrivacyDsarSettingSource privacyDsarSettingSource(FeatureEnablementProperties properties,
                                                             PrivacyDsarSettingSource.Property propertySource,
                                                             ObjectProvider<FeatureEnablementSnapshotHolder> holder) {
        if (properties == null || !properties.databaseSource()) {
            return propertySource;
        }
        return new PrivacyDsarSettingSource.Database(holder.getObject());
    }
}
