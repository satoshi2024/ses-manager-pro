package com.ses.featureenablement.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.featureenablement.condition.FeatureConfigurationItem;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** ENT-FE-C2b（P3-3・P3-7）: 履歴の本文を列の幅（2000）に収まる行へ分け、並べ直すと元の一覧を復元できる。 */
class FeatureEnablementEventDetailTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void 短い内容は1行で空の項目も残る() {
        assertThat(FeatureEnablementEventDetail.configuration(List.of(
                new FeatureConfigurationItem("sendMode", List.of("HTTPS")), new FeatureConfigurationItem("destinations", List.of()))))
                .containsExactly("{\"part\":1,\"parts\":1,\"items\":{\"sendMode\":[\"HTTPS\"],\"destinations\":[]}}");
        assertThat(FeatureEnablementEventDetail.codes(List.of("a"), List.of()))
                .containsExactly("{\"part\":1,\"parts\":1,\"items\":{\"added\":[\"a\"],\"removed\":[]}}");
    }

    @Test
    void 長い一覧は列の幅に収まる複数の行に分かれ順番どおりに復元できる() throws Exception {
        for (int length : new int[]{5, 64, 300, 900}) {
            List<String> clients = IntStream.range(0, 150).mapToObj(i -> ("c" + i + "-" + "x".repeat(900)).substring(0,
                    Math.max(length, 6))).toList();
            List<String> proxies = IntStream.range(0, 40).mapToObj(i -> "p" + i + "\"\\").toList();
            List<String> rows = FeatureEnablementEventDetail.configuration(List.of(
                    new FeatureConfigurationItem("environmentId", List.of("tenant-a")),
                    new FeatureConfigurationItem("allowedClients", clients), new FeatureConfigurationItem("trustedProxies", proxies)));
            List<String> restoredClients = new ArrayList<>();
            List<String> restoredProxies = new ArrayList<>();
            for (int i = 0; i < rows.size(); i++) {
                assertThat(rows.get(i)).hasSizeLessThanOrEqualTo(FeatureEnablementEventDetail.MAX);
                JsonNode row = JSON.readTree(rows.get(i));
                assertThat(row.get("part").asInt()).isEqualTo(i + 1);
                assertThat(row.get("parts").asInt()).isEqualTo(rows.size());
                row.path("items").path("allowedClients").forEach(value -> restoredClients.add(value.asText()));
                row.path("items").path("trustedProxies").forEach(value -> restoredProxies.add(value.asText()));
            }
            assertThat(restoredClients).isEqualTo(clients);
            assertThat(restoredProxies).isEqualTo(proxies);
        }
    }

    @Test
    void 設定の形を超える値だけはSHA256にして行を壊さない() throws Exception {
        List<String> rows = FeatureEnablementEventDetail.configuration(List.of(
                new FeatureConfigurationItem("destinations", List.of("x".repeat(5000), "hooks.example:443"))));
        assertThat(rows).singleElement().satisfies(row -> assertThat(row).hasSizeLessThanOrEqualTo(2000));
        JsonNode values = JSON.readTree(rows.get(0)).path("items").path("destinations");
        assertThat(values.get(0).asText()).startsWith("sha256:").hasSize(71);
        assertThat(values.get(1).asText()).isEqualTo("hooks.example:443");
    }
}
