package com.ses.featureenablement.config;

import com.ses.featureenablement.catalog.FeatureEnablementCatalog;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 機能の開放の目録の bean（code の正本。design §4.1）。 */
@Configuration
public class FeatureEnablementCatalogConfiguration {

    @Bean
    public FeatureEnablementCatalog featureEnablementCatalog() {
        return FeatureEnablementCatalog.standard();
    }
}
