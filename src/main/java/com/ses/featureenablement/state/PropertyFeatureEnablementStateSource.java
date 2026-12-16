package com.ses.featureenablement.state;

import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitchProperties;

import java.util.List;
import java.util.Optional;

/**
 * property の源（dev・test の既定。design §3.1）。現在の {@code FeatureSwitchProperties.toggle(feature).isEnabled()} と、
 * 設定の値は持たない。世代は 0 固定。
 */
public class PropertyFeatureEnablementStateSource implements FeatureEnablementStateSource {

    private final FeatureSwitchProperties properties;

    public PropertyFeatureEnablementStateSource(FeatureSwitchProperties properties) {
        this.properties = properties;
    }

    @Override
    public boolean isOpen(Feature feature) {
        if (feature == null || properties == null) {
            return false;
        }
        FeatureSwitchProperties.Toggle toggle = properties.toggle(feature);
        // 設定キーの欠落（Toggleがnull）はOFF扱い。真偽値として解釈できない値はbind時に失敗し起動しない。
        return toggle != null && toggle.isEnabled();
    }

    @Override
    public Optional<String> setting(String key) {
        // property の源が返す設定は無い（旧 NF02 の公開範囲は撤去した）。
        return Optional.empty();
    }

    @Override
    public long generation() {
        return 0L;
    }

    @Override
    public List<String> closedReasons(Feature feature) {
        return isOpen(feature) ? List.of() : List.of("property.disabled");
    }
}
