package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 日付・日時・月入力欄（Chromium の年・月・日フィールド）の表示幅統一 CSS 契約テスト。
 *
 * <p>日本語/中国語ロケールでは未入力時の {@code ::-webkit-datetime-edit-year-field} に
 * 前後の半角空白（{@code " 年 "}）が入るため、{@code fields-wrapper} を {@code inline-flex} にし
 * {@code year-field} のみに {@code white-space: nowrap} を適用して年・月・日の幅を揃える。
 * Blink の年フィールドは {@code date} / {@code datetime-local} / {@code month} で共通なので、
 * 3 種類すべてを対象にする。
 *
 * <p>セレクタの並び順や空白・改行の書式に依存しないよう、コメントを除いたうえで
 * 規則ブロック（セレクタ集合＋宣言マップ）へ分解して検査する。なお
 * {@code ::-webkit-datetime-edit-*} は UA shadow DOM 内の疑似要素で、ページ JS からは
 * 要素として取得できず {@code getBoundingClientRect()} で実幅を測れないため、
 * 実描画の幅そのものはこの契約テストでは検証できない（実機/目視確認の範囲）。
 */
class DateInputFieldNormalizationCssTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final List<String> TARGET_SHEETS = List.of(
            "static/css/common.css",
            "static/portal/css/portal.css"
    );
    private static final List<String> TYPES = List.of("date", "datetime-local", "month");

    /** 規則ブロック1件：正規化済みセレクタ集合と、プロパティ→正規化済み値。 */
    private record CssRule(Set<String> selectors, Map<String, String> declarations) {
    }

    @Test
    void 共通CSSとポータルCSSに日付入力の年フィールド幅正規化ルールが存在する() throws IOException {
        for (String sheet : TARGET_SHEETS) {
            List<CssRule> rules = parseRules(
                    Files.readString(RESOURCES.resolve(sheet), StandardCharsets.UTF_8));

            // 入力要素自体のフォント指定（3種類すべて）
            CssRule inputRule = findRule(rules, sheet + " input font",
                    rule -> rule.selectors().contains(selector("date", ""))
                            && rule.declarations().containsKey("font-family"));
            for (String type : TYPES) {
                assertThat(inputRule.selectors()).as(sheet + " input " + type)
                        .contains(selector(type, ""));
            }
            assertThat(inputRule.declarations().get("font-family"))
                    .as(sheet + " input font-family").contains("!important");

            // fields-wrapper: inline-flex 化。white-space を付けると datetime-local の
            // 日時区切り空白まで潰れ、line-height を変えると隣の入力欄と高さがずれるため両方禁止。
            CssRule wrapperRule = findRule(rules, sheet + " fields-wrapper",
                    rule -> rule.selectors().contains(selector("date", "::-webkit-datetime-edit-fields-wrapper"))
                            && "inline-flex".equals(rule.declarations().get("display")));
            for (String type : TYPES) {
                assertThat(wrapperRule.selectors()).as(sheet + " wrapper " + type)
                        .contains(selector(type, "::-webkit-datetime-edit-fields-wrapper"));
            }
            assertThat(wrapperRule.declarations()).as(sheet + " fields-wrapper declarations")
                    .containsEntry("align-items", "center")
                    .doesNotContainKeys("white-space", "line-height");

            // year-field のみ nowrap（前後の空白を畳む）
            CssRule yearRule = findRule(rules, sheet + " year-field",
                    rule -> rule.selectors().contains(selector("date", "::-webkit-datetime-edit-year-field"))
                            && "nowrap".equals(rule.declarations().get("white-space")));
            for (String type : TYPES) {
                assertThat(yearRule.selectors()).as(sheet + " year " + type)
                        .contains(selector(type, "::-webkit-datetime-edit-year-field"));
            }

            // 疑似要素のフォント継承：各入力種類が持つフィールドを漏れなく含むこと
            CssRule fontRule = findRule(rules, sheet + " font inheritance",
                    rule -> rule.selectors().contains(selector("date", "::-webkit-datetime-edit"))
                            && rule.declarations().containsKey("font-size"));
            assertThat(fontRule.declarations()).as(sheet + " font inheritance declarations")
                    .containsEntry("font-family", "inherit !important")
                    .containsEntry("font-size", "inherit !important");
            Map<String, List<String>> fieldsByType = Map.of(
                    "date", List.of("", "-fields-wrapper", "-year-field", "-month-field", "-day-field", "-text"),
                    "datetime-local", List.of("", "-fields-wrapper", "-year-field", "-month-field", "-day-field",
                            "-hour-field", "-minute-field", "-second-field", "-millisecond-field", "-ampm-field",
                            "-text"),
                    "month", List.of("", "-fields-wrapper", "-year-field", "-month-field", "-text"));
            fieldsByType.forEach((type, fields) -> fields.forEach(field ->
                    assertThat(fontRule.selectors()).as(sheet + " font " + type + field)
                            .contains(selector(type, "::-webkit-datetime-edit" + field))));
        }
    }

    private static String selector(String type, String pseudo) {
        return "input[type=\"" + type + "\"]" + pseudo;
    }

    private interface RulePredicate {
        boolean test(CssRule rule);
    }

    private static CssRule findRule(List<CssRule> rules, String description, RulePredicate predicate) {
        List<CssRule> matched = rules.stream().filter(predicate::test).toList();
        assertThat(matched).as(description + " rule").hasSize(1);
        return matched.get(0);
    }

    /**
     * コメントを除き、最内側の {@code セレクタ { 宣言 }} ブロックへ分解する。
     * {@code @media} 等の入れ子でも内側の規則が取れる。セレクタは空白を畳み、
     * 属性値の引用符の有無（{@code [type=date]} / {@code [type='date']}）を
     * {@code [type="date"]} へ寄せる。宣言はプロパティを小文字化し値の空白を畳む。
     */
    private static List<CssRule> parseRules(String css) {
        String withoutComments = css.replaceAll("(?s)/\\*.*?\\*/", " ");
        List<CssRule> rules = new ArrayList<>();
        Matcher matcher = Pattern.compile("([^{}]+)\\{([^{}]*)\\}").matcher(withoutComments);
        while (matcher.find()) {
            Set<String> selectors = new LinkedHashSet<>();
            for (String raw : matcher.group(1).split(",")) {
                String normalized = raw.trim()
                        .replaceAll("\\s+", " ")
                        .replaceAll("\\[\\s*([^\\]=~|^$*\\s]+)\\s*=\\s*['\"]?([^\\]'\"\\s]+)['\"]?\\s*\\]",
                                "[$1=\"$2\"]");
                if (!normalized.isEmpty()) {
                    selectors.add(normalized);
                }
            }
            Map<String, String> declarations = new LinkedHashMap<>();
            for (String raw : matcher.group(2).split(";")) {
                int colon = raw.indexOf(':');
                if (colon > 0) {
                    declarations.put(raw.substring(0, colon).trim().toLowerCase(),
                            raw.substring(colon + 1).trim().replaceAll("\\s+", " "));
                }
            }
            if (!selectors.isEmpty()) {
                rules.add(new CssRule(selectors, declarations));
            }
        }
        return rules;
    }
}
