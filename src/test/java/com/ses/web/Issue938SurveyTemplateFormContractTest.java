package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #938: サーベイテンプレート作成でスマホ幅（M1）の質問キー欄・質問文欄が
 * 幅33pxに潰れて入力できない。質問行を折り返し、キー・質問文を1行ずつにし、
 * HR限定はラベルごと44pxの押せる範囲にする。送信値は変えない。
 */
class Issue938SurveyTemplateFormContractTest {

    @Test
    void 質問行は折り返してキーと質問文の幅を確保する() throws IOException {
        String js = read("src/main/resources/static/js/modules/survey-management.js");
        assertThat(js).contains("survey-question-fields", "q-field-key", "q-field-text", "q-field-type",
                "q-key", "q-text", "q-type", "q-conf-label", "q-remove");
        // 固定幅セレクトと折り返さない横並びが残っていない
        assertThat(js).doesNotContain("style=\"width:180px\"", "d-flex gap-2 mb-1");
        String css = read("src/main/resources/static/css/common.css");
        // #1746: 可視ラベル付きラッパー（.q-field-*）側が幅の配分を持ち、入力はその中で全幅
        assertThat(css).contains(".survey-question-fields {", "flex-wrap: wrap");
        assertThat(cssBlock(css, ".survey-question-fields .q-field-key")).contains("flex: 1 1 12rem");
        assertThat(cssBlock(css, ".survey-question-fields .q-field-text")).contains("flex: 2 1 16rem");
        assertThat(cssBlock(css, ".survey-question-fields .q-field-type")).contains("flex: 0 1 11.25rem");
        for (String input : new String[]{".q-key", ".q-text", ".q-type"}) {
            assertThat(cssBlock(css, ".survey-question-fields " + input)).as(input).contains("width: 100%");
        }
    }

    @Test
    void HR限定と削除と追加は44pxの押せる範囲になる() throws IOException {
        String css = read("src/main/resources/static/css/common.css");
        // 件数ではなく selector ごとに、44px（2.75rem）の押せる範囲を持つことを検査する
        for (String selector : new String[]{".survey-question-fields .q-key",
                ".survey-question-fields .q-text", ".survey-question-fields .q-type",
                ".survey-question-fields .q-conf-label", ".survey-question-fields .q-remove",
                ".survey-question-add"}) {
            assertThat(cssBlock(css, selector)).as(selector).contains("min-height: 2.75rem");
        }
        assertThat(cssBlock(css, ".survey-question-fields .q-remove")).contains("min-width: 2.75rem");
        String html = read("src/main/resources/templates/surveys/index.html");
        assertThat(html).contains("survey-question-add\" id=\"question-add\"");
    }

    @Test
    void キャンペーン期間の開始終了も折り返す() throws IOException {
        String html = read("src/main/resources/templates/surveys/index.html");
        assertThat(html).contains("survey-campaign-period", "id=\"campaign-from\"",
                "id=\"campaign-to\"");
        String css = read("src/main/resources/static/css/common.css");
        assertThat(css).contains(".survey-campaign-period {", "flex: 1 1 10rem");
    }

    @Test
    void 送信値と検証は不変で質問キーは4言語表示になる() throws IOException {
        String js = read("src/main/resources/static/js/modules/survey-management.js");
        assertThat(js).contains(
                "questions.push({ key, text, type: row.querySelector('.q-type').value, "
                        + "confidential: row.querySelector('.q-conf').checked })",
                "row.querySelector('.q-key').value.trim()",
                "row.querySelector('.q-text').value.trim()",
                "survey.questionIncomplete",
                "'survey.questionKey'", "'survey.questionType'", "'common.delete'");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties props = new Properties();
            props.load(new StringReader(read("src/main/resources/" + bundle)));
            assertThat(props.getProperty("survey.questionKey")).as(bundle).isNotBlank();
            assertThat(props.getProperty("survey.questionType")).as(bundle).isNotBlank();
            if (bundle.contains("_ko") || bundle.contains("_zh_CN")) {
                assertThat(props.getProperty("survey.questionKey"))
                        .doesNotContain("・", "要员").doesNotMatch(".*[\\u3040-\\u30FF].*");
                assertThat(props.getProperty("survey.questionType"))
                        .doesNotContain("・", "要员").doesNotMatch(".*[\\u3040-\\u30FF].*");
            }
        }
    }

    /** selector が属する宣言ブロック（グループ化された selector でも同じブロックを返す）。 */
    private String cssBlock(String css, String selector) {
        int at = css.indexOf(selector);
        assertThat(at).as(selector).isNotNegative();
        int open = css.indexOf('{', at);
        int close = css.indexOf('}', open);
        assertThat(open).as(selector).isNotNegative();
        assertThat(close).as(selector).isGreaterThan(open);
        return css.substring(open, close);
    }

    private String read(String path) throws IOException {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }
}
