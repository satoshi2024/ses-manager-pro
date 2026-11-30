package com.ses.importcenter.metadata;

import com.ses.featureenablement.config.FeatureEnablementProperties;
import com.ses.featureenablement.state.FeatureEnablementSnapshotHolder;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

/**
 * NF-06 の取込元の許可の名単の源の選択（feature-enablement-console design §8.3。FE-B02・FE-E02・ENT-FE-C2）。
 * {@code app.feature-enablement.source} が {@code database} なら画面で変える設定から読む源、それ以外は property の源
 * （{@code FeatureEnablementStateSourceConfiguration} と同じ選び方）。
 */
@Configuration
public class ImportAdmissionSettingSourceConfiguration {

    @Bean
    public ImportAdmissionSettingSource.Property propertyImportAdmissionSettingSource(
            ImportAdmissionProperties properties, FeatureEnablementTenant tenant) {
        return new ImportAdmissionSettingSource.Property(properties, tenant);
    }

    @Bean
    @Primary
    public ImportAdmissionSettingSource importAdmissionSettingSource(
            FeatureEnablementProperties properties, ImportAdmissionSettingSource.Property propertySource,
            ObjectProvider<FeatureEnablementSnapshotHolder> holder, FeatureEnablementTenant tenant) {
        if (properties == null || !properties.databaseSource()) {
            return propertySource;
        }
        return new ImportAdmissionSettingSource.Database(holder.getObject(), tenant);
    }
}
