package com.ses.importcenter.metadata;

import com.ses.config.feature.FeatureSwitchProperties;
import com.ses.config.feature.FeatureSwitches;
import com.ses.featureenablement.state.FeatureEnablementSnapshot;
import com.ses.featureenablement.state.FeatureEnablementTenant;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Profile;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Q-5・FE-B02（feature-enablement-console design §8.3、requirements §7）: prod の起動時の取込元の許可の名単の確認は、NF-06 の ON・OFF と
 * 名単の不足に関係なく起動を止めない（NF-06 を閉じるのは {@code ImportCenterEnablementConditions}）。名単は源
 * （{@link ImportAdmissionSettingSource}）から読む（ENT-FE-C2）。
 */
class ImportAdmissionStartupValidatorTest {
    @Test
    void prod_profileでだけ登録される() {
        assertArrayEquals(new String[]{"prod"}, ImportAdmissionStartupValidator.class.getAnnotation(Profile.class).value());
    }

    @Test
    void NF06のONとOFFのどちらでも名単の不足で起動を止めない() {
        for (boolean enabled : new boolean[]{true, false}) {
            for (List<String> codes : List.of(List.<String>of(), List.of("9broken"), List.of("legacy-crm"),
                    java.util.stream.IntStream.rangeClosed(1, 51).mapToObj(i -> "src" + i).toList())) {
                assertDoesNotThrow(() -> validator(codes, enabled).validate(), "nf06=" + enabled);
            }
        }
    }

    @Test
    void 名単は源から読む() {
        AtomicInteger reads = new AtomicInteger();
        ImportAdmissionSettingSource counting = new ImportAdmissionSettingSource() {
            @Override
            public ImportAdmissionPolicy.Evaluation current() {
                reads.incrementAndGet();
                return ImportAdmissionPolicy.evaluate("default", List.of("legacy-crm"));
            }

            @Override
            public ImportAdmissionPolicy.Evaluation fromSnapshot(FeatureEnablementSnapshot snapshot) {
                return current();
            }
        };
        ImportAdmissionStartupValidator validator = new ImportAdmissionStartupValidator(counting, provider(true));
        assertDoesNotThrow(validator::validate);
        assertEquals(1, reads.get());
    }

    private static ImportAdmissionStartupValidator validator(List<String> codes, boolean nf06Enabled) {
        ImportAdmissionProperties properties = new ImportAdmissionProperties();
        properties.setSourceCodes(codes);
        return new ImportAdmissionStartupValidator(new ImportAdmissionSettingSource.Property(properties,
                FeatureEnablementTenant.fixed("default")), provider(nf06Enabled));
    }

    private static ObjectProvider<FeatureSwitches> provider(boolean nf06Enabled) {
        FeatureSwitchProperties switches = new FeatureSwitchProperties();
        switches.getNf06().setEnabled(nf06Enabled);
        @SuppressWarnings("unchecked")
        ObjectProvider<FeatureSwitches> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(new FeatureSwitches(switches));
        return provider;
    }
}
