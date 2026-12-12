package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** #205: 商流位置の表示名はフォーム・絞り込み・一覧・詳細で同一にする。 */
class Issue205CommercialFlowLabelTest {
    @Test
    void formLabelsMatchEnumLabelsInAllLocales() throws Exception {
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = new Properties();
            try (var in = new ClassPathResource(bundle).getInputStream()) {
                props.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
            for (String key : new String[]{"prime", "primary", "secondary", "other"}) {
                assertThat(props.getProperty("customer.commercialFlow." + key))
                        .as(bundle + " " + key)
                        .isEqualTo(props.getProperty("enum.customerCommercialFlow." + key));
            }
        }
        String detail = new ClassPathResource("static/js/modules/customer-detail.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(detail).contains("SES.i18n.e('customerCommercialFlow', c.commercialFlow)");
    }
}
