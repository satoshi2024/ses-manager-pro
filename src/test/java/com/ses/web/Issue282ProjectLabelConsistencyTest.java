package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/** #282: リモート区分・ステータスの表示名はモーダル/絞り込み/一覧/詳細で同一にする。 */
class Issue282ProjectLabelConsistencyTest {
    @Test
    void formLabelsMatchEnumLabelsInAllLocales() throws Exception {
        Map<String, String> mapping = Map.ofEntries(
                Map.entry("project.modal.remote.none", "enum.remoteType.none"),
                Map.entry("project.modal.remote.hybrid", "enum.remoteType.hybrid"),
                Map.entry("project.modal.remote.full", "enum.remoteType.full"),
                Map.entry("project.status.open", "enum.projectStatus.open"),
                Map.entry("project.status.interviewing", "enum.projectStatus.selecting"),
                Map.entry("project.status.filled_detail", "enum.projectStatus.filled"),
                Map.entry("project.status.closed", "enum.projectStatus.closed"),
                Map.entry("project.remoteType.onsite", "enum.remoteType.none"),
                Map.entry("project.remoteType.remote", "enum.remoteType.full"),
                Map.entry("project.remoteType.hybrid", "enum.remoteType.hybrid"),
                Map.entry("project.status.screening", "enum.projectStatus.selecting"),
                Map.entry("project.status.filled", "enum.projectStatus.filled"));
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = new Properties();
            try (var in = new ClassPathResource(bundle).getInputStream()) {
                props.load(new InputStreamReader(in, StandardCharsets.UTF_8));
            }
            mapping.forEach((formKey, enumKey) -> assertThat(props.getProperty(formKey))
                    .as(bundle + " " + formKey).isEqualTo(props.getProperty(enumKey)));
        }
        String list = new ClassPathResource("static/js/modules/project.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(list).contains("SES.i18n.e('remoteType', proj.remoteType)")
                .doesNotContain("SES.i18n.e('remoteType', '不可')");
        String detail = new ClassPathResource("static/js/modules/project-detail.js")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(detail).contains("SES.i18n.e('projectStatus', p.status)")
                .contains("SES.i18n.e('remoteType', p.remoteType)");
    }
}
