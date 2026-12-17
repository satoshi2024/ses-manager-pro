package com.ses.privacy.production;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.BindException;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code privacy.*} の公開スイッチ（§5.1）。既定ON（画面「機能の開放」を撤去した時に全て開いた）、真偽値でない値は起動失敗。 */
class PrivacyFeaturePropertiesTest {

    @Test
    void 新規インスタンスと設定なしのbindは両方ともON() {
        PrivacyFeatureProperties fresh = new PrivacyFeatureProperties();
        assertTrue(fresh.getRetention().isEnabled());

        PrivacyFeatureProperties bound = bind(Map.of());
        assertTrue(bound.getRetention().isEnabled());
    }

    @Test
    void retentionはOFFにでき撤去したdsarの値はどのスイッチも変えない() {
        PrivacyFeatureProperties retentionOff = bind(Map.of("privacy.retention.enabled", "false"));
        assertFalse(retentionOff.getRetention().isEnabled());

        PrivacyFeatureProperties dsarOff = bind(Map.of("privacy.dsar.enabled", "false"));
        assertTrue(dsarOff.getRetention().isEnabled());
    }

    @Test
    void 真偽値として解釈できない値はOFFに倒さずbind失敗にする() {
        assertThrows(BindException.class, () -> bind(Map.of("privacy.retention.enabled", "ture")));
    }

    /** #696: 二人の確認は既定で求めず（1名運用）、true で従来の分離に戻る。真偽値でない値は bind 失敗。 */
    @Test
    void 二人の確認は既定で求めずtrueで求める() {
        assertFalse(new PrivacyFeatureProperties().twoPersonRuleEnabled().getAsBoolean());
        assertFalse(bind(Map.of()).twoPersonRuleEnabled().getAsBoolean());
        assertTrue(bind(Map.of("privacy.two-person-rule.enabled", "true")).twoPersonRuleEnabled().getAsBoolean());
        assertFalse(bind(Map.of("privacy.two-person-rule.enabled", "false")).twoPersonRuleEnabled().getAsBoolean());
        assertThrows(BindException.class, () -> bind(Map.of("privacy.two-person-rule.enabled", "ture")));
    }

    private static PrivacyFeatureProperties bind(Map<String, Object> values) {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(new MapPropertySource("test", values));
        return new Binder(ConfigurationPropertySources.from(sources))
                .bind("privacy", Bindable.of(PrivacyFeatureProperties.class))
                .orElseGet(PrivacyFeatureProperties::new);
    }
}
