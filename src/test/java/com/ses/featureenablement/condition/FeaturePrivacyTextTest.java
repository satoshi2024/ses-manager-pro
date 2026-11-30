package com.ses.featureenablement.condition;

import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * ENT-FE-C3b（C3 の独立 review の P2-4）: 保存期間の規則は、説明の照会と登録・有効化にだけ使い、今ある消去の処理（文書の保存期限・取込みの
 * 抽出本文・AI の提案等）はどれも規則を見ない。「規則が無ければ消えない」「規則が消去に効く」と書くと、管理者が保全（hold）を掛けずに済むと
 * 誤解して、消してはいけない記録を失う。
 */
class FeaturePrivacyTextTest {

    /** 規則と消去を結び付ける文言（言語ごと）。 */
    private static final Map<String, List<String>> UNTRUE = Map.of(
            "messages.properties", List.of("処分しません", "消す処理に効き", "規則の無い記録"),
            "messages_en.properties", List.of("disposed of", "affect the deletion", "records without a rule"),
            "messages_ko.properties", List.of("처분하지 않", "지우는 처리에 적용", "규칙이 없는 기록"),
            "messages_zh_CN.properties", List.of("不会被处置", "影响个人信息的删除", "没有规则的记录"));
    /** 保全（hold）を促す文言（言語ごと）。 */
    private static final Map<String, String> PRESERVE = Map.of("messages.properties", "保全", "messages_en.properties",
            "preserve", "messages_ko.properties", "보전", "messages_zh_CN.properties", "保全");

    @Test
    void 保存期間の規則が消去に効くとは書かず消してはいけない記録は保全するよう案内する() throws Exception {
        for (Map.Entry<String, List<String>> entry : UNTRUE.entrySet()) {
            Properties messages = load(entry.getKey());
            for (String key : List.of("featureEnablement.information.retentionPolicies",
                    "featureEnablement.unitAbout.NF07_RETENTION", "featureEnablement.unitImpact.NF07_RETENTION")) {
                for (String untrue : entry.getValue()) {
                    assertThat(messages.getProperty(key)).as(entry.getKey() + ": " + key).doesNotContain(untrue);
                }
            }
            assertThat(messages.getProperty("featureEnablement.unitImpact.NF07_RETENTION")).as(entry.getKey())
                    .containsIgnoringCase(PRESERVE.get(entry.getKey()));
        }
    }

    private static Properties load(String bundle) throws Exception {
        Properties properties = new Properties();
        try (Reader reader = new InputStreamReader(FeaturePrivacyTextTest.class.getResourceAsStream("/" + bundle),
                StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
