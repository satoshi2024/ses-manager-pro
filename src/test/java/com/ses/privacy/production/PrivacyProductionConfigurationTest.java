package com.ses.privacy.production;

import com.ses.config.feature.Feature;
import com.ses.config.feature.FeatureSwitchProperties;
import com.ses.config.feature.FeatureSwitches;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;

import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * W3-14b・FE-C02: prod の policy source を読む条件（{@link PrivacyProductionConfiguration#retentionSourceEnabled}）は NF07 保持・保全の
 * 実効値（{@link FeatureSwitches#isEnabled}）で決まり、生の flag を自前で読まない。判定部品が
 * 無い・例外なら読まない（review P3-9）。条件は照会のたびに評価する。
 */
class PrivacyProductionConfigurationTest {

    @Test
    void NF07がOFFならsourceを読まずONなら読む() {
        PrivacyFeatureProperties flags = new PrivacyFeatureProperties();
        flags.getRetention().setEnabled(false);
        BooleanSupplier enabled = PrivacyProductionConfiguration.retentionSourceEnabled(provider(switches(flags)));

        assertFalse(enabled.getAsBoolean());
        flags.getRetention().setEnabled(true);
        assertTrue(enabled.getAsBoolean(), "照会のたびに評価し直す");
        flags.getRetention().setEnabled(false);
        assertFalse(enabled.getAsBoolean());
    }

    @Test
    void 判定部品が無い_例外ならsourceを読まない() {
        assertFalse(PrivacyProductionConfiguration.retentionSourceEnabled(provider(null)).getAsBoolean());
        assertFalse(PrivacyProductionConfiguration.retentionSourceEnabled(null).getAsBoolean());

        FeatureSwitches broken = mock(FeatureSwitches.class);
        when(broken.isEnabled(Feature.NF07_RETENTION)).thenThrow(new IllegalStateException("broken"));
        assertFalse(PrivacyProductionConfiguration.retentionSourceEnabled(provider(broken)).getAsBoolean());
    }

    private static FeatureSwitches switches(PrivacyFeatureProperties flags) {
        FeatureSwitchProperties properties = new FeatureSwitchProperties();
        properties.usePrivacyFeatureProperties(flags);
        return new FeatureSwitches(properties);
    }

    @SuppressWarnings("unchecked")
    private static ObjectProvider<FeatureSwitches> provider(FeatureSwitches switches) {
        ObjectProvider<FeatureSwitches> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(switches);
        return provider;
    }
}
