package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 日付・日時入力欄（Chromium の年・月・日フィールド）の表示幅統一 CSS 契約テスト。
 *
 * <p>日本語/中国語ロケールでは未入力時の {@code ::-webkit-datetime-edit-year-field} に
 * 前後の半角空白（{@code " 年 "}）が入るため、{@code fields-wrapper} を {@code inline-flex} にし
 * {@code year-field} のみに {@code white-space: nowrap} を適用して年・月・日の幅を揃える。
 */
class DateInputFieldNormalizationCssTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final List<String> TARGET_SHEETS = List.of(
            "static/css/common.css",
            "static/portal/css/portal.css"
    );

    @Test
    void 共通CSSとポータルCSSに日付入力の年フィールド幅正規化ルールが存在する() throws IOException {
        for (String sheet : TARGET_SHEETS) {
            String css = Files.readString(RESOURCES.resolve(sheet), StandardCharsets.UTF_8);

            String wrapperRule = findRuleBlock(css,
                    "input\\[type=\"date\"\\]::-webkit-datetime-edit-fields-wrapper,\\s*"
                            + "input\\[type=\"datetime-local\"\\]::-webkit-datetime-edit-fields-wrapper");
            assertThat(wrapperRule).as(sheet + " fields-wrapper")
                    .contains("display: inline-flex;")
                    .contains("align-items: center;")
                    .contains("line-height: normal;")
                    // fields-wrapper に white-space: nowrap を付けると datetime-local の日時区切り空白まで潰れるため禁止
                    .doesNotContain("white-space:");

            String yearRule = findRuleBlock(css,
                    "input\\[type=\"date\"\\]::-webkit-datetime-edit-year-field,\\s*"
                            + "input\\[type=\"datetime-local\"\\]::-webkit-datetime-edit-year-field");
            assertThat(yearRule).as(sheet + " year-field")
                    .contains("white-space: nowrap;");

            String fontInheritRule = findRuleBlock(css,
                    "input\\[type=\"date\"\\]::-webkit-datetime-edit,[\\s\\S]*?"
                            + "input\\[type=\"datetime-local\"\\]::-webkit-datetime-edit-text");
            assertThat(fontInheritRule).as(sheet + " font inheritance")
                    .contains("font-family: inherit !important;")
                    .contains("font-size: inherit !important;");
        }
    }

    private static String findRuleBlock(String css, String selectorRegex) {
        Matcher matcher = Pattern.compile("(?m)^" + selectorRegex + "\\s*\\{([^}]*)\\}").matcher(css);
        assertThat(matcher.find()).as("CSS rule for: " + selectorRegex).isTrue();
        return matcher.group(1);
    }
}
