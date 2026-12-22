package com.ses.web;

import com.ses.service.ai.AiGatewayRequest;
import com.ses.service.ai.AiPiiMasker;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #937: AI評価画面（dev/test限定）の内部コード表示・言語混在・大きな空白。
 * 項目名・理由・セグメント・状態・ユースケースは表示名（4言語）で出し、
 * コードは補助表示に回す。カードは高さをそろえず一覧内だけ縦スクロールさせる。
 */
class Issue937AiEvaluationDisplayContractTest {

    private static final String[] BUNDLES = {"messages.properties", "messages_en.properties",
            "messages_ko.properties", "messages_zh_CN.properties"};

    @Test
    void サンプル項目は許可項目の全件に4言語の表示名がある() throws IOException {
        for (String bundle : BUNDLES) {
            Properties props = load(bundle);
            for (String field : AiPiiMasker.ALLOWED_SEND) {
                assertThat(props.getProperty("ai.evaluation.field." + field))
                        .as(bundle + " field " + field).isNotBlank();
            }
        }
    }

    @Test
    void ユースケースと状態と理由とセグメント軸に4言語の表示名がある() throws Exception {
        // ユースケースは手書き一覧ではなく AiGatewayRequest の USE_* 定数を
        // 走査する（取込系3種のような追加漏れを定数追加時に検出するため）
        List<String> keys = new ArrayList<>();
        for (Field field : AiGatewayRequest.class.getFields()) {
            if (field.getName().startsWith("USE_")
                    && Modifier.isStatic(field.getModifiers())
                    && field.getType() == String.class) {
                keys.add("ai.evaluation.useCase." + field.get(null));
            }
        }
        assertThat(keys).as("USE_* 定数が走査できていること").hasSizeGreaterThanOrEqualTo(8);
        keys.addAll(List.of(
                "ai.evaluation.status.ACTIVE", "ai.evaluation.status.SHADOW",
                "ai.evaluation.status.RETIRED",
                "ai.evaluation.reason.TIMING", "ai.evaluation.reason.SKILL_MISMATCH",
                "ai.evaluation.reason.PRICE_MISMATCH", "ai.evaluation.reason.SKILL_MATCH",
                "ai.evaluation.reason.OTHER", "ai.evaluation.reason.OTHER_REDACTED",
                "ai.evaluation.segment.skill", "ai.evaluation.segment.location",
                "ai.evaluation.segment.price",
                // JS が参照するのに未定義だったキー（#930 の趣旨で補完）
                "approval.action.failed", "error.pwa.conflict"));
        for (String bundle : BUNDLES) {
            Properties props = load(bundle);
            for (String key : keys) {
                assertThat(props.getProperty(key)).as(bundle + " " + key).isNotBlank();
            }
        }
        // 訳の微修正: ボタン文言として自然な英語・状態として分かる韓国語
        assertThat(load("messages_en.properties")
                .getProperty("asset.inventory.checkInput")).isEqualTo("Record Check");
        assertThat(load("messages_ko.properties")
                .getProperty("ai.evaluation.status.RETIRED")).isEqualTo("사용 종료");
        // 日本語画面で内部コードや英語見出しがそのまま出ない
        Properties ja = load("messages.properties");
        assertThat(ja.getProperty("ai.evaluation.col.version")).isEqualTo("バージョン");
        assertThat(ja.getProperty("ai.evaluation.col.cost")).isEqualTo("費用（円）");
        assertThat(ja.getProperty("ai.evaluation.lead")).doesNotContain("version", "segment");
        assertThat(ja.getProperty("ai.evaluation.useCase.LEARNING_CANDIDATE")).isEqualTo("学習候補");
        assertThat(ja.getProperty("ai.evaluation.useCase.MANAGEMENT_COPILOT")).isEqualTo("経営コパイロット");
        // ko/zh に中黒・仮名・「要员」の残留がない
        for (String bundle : new String[]{"messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = load(bundle);
            props.stringPropertyNames().stream()
                    .filter(k -> k.startsWith("ai.evaluation."))
                    .forEach(k -> assertThat(props.getProperty(k))
                            .as(bundle + " " + k)
                            .doesNotContain("・", "要员")
                            .doesNotMatch(".*[\\u3040-\\u30FF].*"));
        }
    }

    @Test
    void 内部コードは表示名と補助表示で出し生のまま出さない() throws IOException {
        String js = read("src/main/resources/static/js/modules/ai-evaluation.js");
        assertThat(js).contains("STATUS_LABEL_KEYS", "REASON_LABEL_KEYS", "SEGMENT_LABEL_KEYS",
                "'ai.evaluation.status.ACTIVE'", "'ai.evaluation.reason.TIMING'",
                "'ai.evaluation.segment.skill'", "function formatSegment(segment)",
                "codeLabelHtml(STATUS_LABEL_KEYS, row.status",
                "codeLabelHtml(REASON_LABEL_KEYS, r.reasonCode",
                "formatSegment(s.segment)", "SAMPLE_FIELD_ORDER");
        // 生コード・内部書式の直接描画が残っていない
        assertThat(js).doesNotContain("SES.escapeHtml(r.reasonCode)",
                "SES.escapeHtml(s.segment", "SES.escapeHtml(row.status");
        // セグメントの単価は円表記、必須充足率は百分率、真偽は はい/いいえ
        assertThat(js).contains("'¥' + n.toLocaleString('ja-JP')",
                "ruleScore.mustCoverage", "'common.yes'", "'common.no'");
    }

    @Test
    void カードは高さをそろえず一覧内スクロールで表は最小幅を持つ() throws IOException {
        String html = read("src/main/resources/templates/ai/evaluation.html");
        assertThat(html).doesNotContain("h-100", ">version</th>", ">precision@5</th>",
                ">latency p95</th>", ">cost</th>");
        assertThat(html).contains("align-items-start", "ai-eval-table",
                "ai-eval-card-body\" id=\"aiEvalSamples\"",
                "ai-eval-card-body\" id=\"aiEvalReasons\"",
                "ai-eval-card-body\" id=\"aiEvalSegments\"");
        String css = read("src/main/resources/static/css/common.css");
        assertThat(css).contains(".ai-eval-table {", "min-width: 44rem",
                ".ai-eval-card-body {", "max-height: 32rem", "overflow-y: auto");
    }

    private Properties load(String bundle) throws IOException {
        Properties props = new Properties();
        props.load(new StringReader(read("src/main/resources/" + bundle)));
        return props;
    }

    private String read(String path) throws IOException {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }
}
