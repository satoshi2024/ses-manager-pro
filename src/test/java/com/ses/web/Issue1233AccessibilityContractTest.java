package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #1233: 読み上げ用の名前が無い入力欄・ボタン・ページ送り（axe-core の
 * label / select-name / button-name / link-name ほか）への回帰防止。
 *
 * <p>テンプレート静的走査で「名前なし」を 0 に固定し、共通部品
 * （日付ピッカー・ページ送り・提案カード・タブ・進捗バー）と
 * 動的生成要素への安全網（common.js の SES.a11y）の契約を固定する。
 */
class Issue1233AccessibilityContractTest {

    private static final Pattern ATTR = Pattern.compile("([:\\w-]+)\\s*=\\s*\"([^\"]*)\"");
    private static final Pattern TAG_NAME = Pattern.compile("<([a-zA-Z][\\w-]*)");

    private record Tag(int start, int end, String name, String text) {
    }

    private String read(String path) throws Exception {
        try (InputStream in = new ClassPathResource(path).getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private String read(Resource r) throws Exception {
        try (InputStream in = r.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    /** 属性値の中の {@code >}（th:if の比較等）で切れないタグ走査。 */
    private List<Tag> scanTags(String s) {
        List<Tag> tags = new ArrayList<>();
        int i = 0;
        while (true) {
            int j = s.indexOf('<', i);
            if (j < 0) {
                return tags;
            }
            Matcher m = TAG_NAME.matcher(s.substring(j));
            if (!m.lookingAt()) {
                i = j + 1;
                continue;
            }
            int k = j + 1;
            char quote = 0;
            while (k < s.length()) {
                char c = s.charAt(k);
                if (quote != 0) {
                    if (c == quote) {
                        quote = 0;
                    }
                } else if (c == '"' || c == '\'') {
                    quote = c;
                } else if (c == '>') {
                    break;
                }
                k++;
            }
            if (k >= s.length()) {
                return tags;
            }
            tags.add(new Tag(j, k + 1, m.group(1).toLowerCase(), s.substring(j, k + 1)));
            i = k + 1;
        }
    }

    private Map<String, String> attrs(String tag) {
        Map<String, String> map = new HashMap<>();
        Matcher m = ATTR.matcher(tag);
        while (m.find()) {
            map.put(m.group(1).toLowerCase(), m.group(2));
        }
        return map;
    }

    private boolean has(Map<String, String> attrs, String... names) {
        for (String name : names) {
            String v = attrs.get(name);
            if (v != null && !v.isBlank()) {
                return true;
            }
        }
        return false;
    }

    private String innerOf(String s, Tag tag) {
        int close = s.toLowerCase().indexOf("</" + tag.name(), tag.end());
        return close < 0 ? "" : s.substring(tag.end(), close);
    }

    @Test
    void テンプレートの入力欄とボタンとリンクに読み上げ名がある() throws Exception {
        List<String> offenders = new ArrayList<>();
        Resource[] templates = new PathMatchingResourcePatternResolver()
                .getResources("classpath:templates/**/*.html");
        assertTrue(templates.length > 100, "テンプレート走査対象が少なすぎます: " + templates.length);
        for (Resource r : templates) {
            String s = read(r);
            List<Tag> tags = scanTags(s);
            Set<String> labelFor = new HashSet<>();
            List<int[]> labelSpans = new ArrayList<>();
            for (Tag t : tags) {
                if (t.name().equals("label")) {
                    String f = attrs(t.text()).get("for");
                    if (f != null) {
                        labelFor.add(f);
                    }
                    int close = s.toLowerCase().indexOf("</label", t.end());
                    if (close >= 0) {
                        labelSpans.add(new int[]{t.start(), close});
                    }
                }
            }
            for (Tag t : tags) {
                Map<String, String> a = attrs(t.text());
                boolean named = has(a, "aria-label", "th:aria-label", "aria-labelledby",
                        "title", "th:title");
                switch (t.name()) {
                    case "input", "select", "textarea" -> {
                        String type = a.getOrDefault("type", "text").toLowerCase();
                        if (type.equals("hidden")) {
                            continue;
                        }
                        if (List.of("submit", "reset", "button", "image").contains(type)
                                && has(a, "value", "th:value", "alt")) {
                            named = true;
                        }
                        if (a.get("id") != null && labelFor.contains(a.get("id"))) {
                            named = true;
                        }
                        for (int[] span : labelSpans) {
                            if (span[0] <= t.start() && t.start() < span[1]) {
                                named = true;
                            }
                        }
                    }
                    case "button", "a" -> {
                        if (t.name().equals("a") && !has(a, "href", "th:href")) {
                            continue;
                        }
                        // 原本ファイル名リンクは JS がファイル名を文言として入れる
                        if ("rv-originalFile".equals(a.get("id"))) {
                            continue;
                        }
                        String inner = innerOf(s, t);
                        String text = inner.replaceAll("<[^>]+>", " ")
                                .replaceAll("&[a-z]+;|&#\\d+;", " ").trim();
                        if (!text.isEmpty() || t.text().contains("th:text")
                                || inner.contains("th:text")
                                || inner.matches("(?s).*<img[^>]*\\balt\\s*=\\s*\"[^\"]+\".*")) {
                            named = true;
                        }
                    }
                    default -> {
                        continue;
                    }
                }
                if (!named) {
                    offenders.add(r.getFilename() + " " + t.text().replaceAll("\\s+", " "));
                }
            }
        }
        assertTrue(offenders.isEmpty(),
                "読み上げ名の無い入力欄・ボタン・リンクが残っています"
                        + "（label の for 関連付けか aria-label を付けてください）: " + offenders);
    }

    @Test
    void 共通部品のアクセシビリティ契約() throws Exception {
        // 日付ピッカー: textbox に aria-expanded は付けられない（aria-allowed-attr）
        String datePicker = read("static/js/date-picker.js");
        assertTrue(datePicker.contains("aria-haspopup"), "日付欄の aria-haspopup が消えています");
        assertTrue(!datePicker.contains("setAttribute('aria-expanded'"),
                "日付入力欄（textbox）に aria-expanded を戻さないでください");

        // ページ送り: 前へ・次への矢印に名前、現在ページに aria-current
        String common = read("static/js/common.js");
        assertTrue(common.contains("common.page.prev") && common.contains("common.page.next"),
                "ページ送りの前へ・次への読み上げ名が消えています");
        assertTrue(common.contains("aria-current=\"page\""), "現在ページの aria-current が消えています");
        // 動的生成要素への安全網とスクロール領域のキーボード到達
        assertTrue(common.contains("SES.a11y.init()"), "SES.a11y の初期化が消えています");
        assertTrue(common.contains("focusableScroll") && common.contains("data-a11y-scrollable"),
                "スクロール領域の tabindex 補完が消えています");

        // 提案カード: 題名が実ボタンで Tab / Enter / Space で開ける
        String kanban = read("static/js/modules/proposal-kanban.js");
        assertTrue(kanban.contains("kanban-card-open")
                        && kanban.contains("<button type=\"button\" class=\"kanban-card-title kanban-card-open\""),
                "提案カード題名のボタン化が消えています");

        // 契約詳細の派遣記録タブ: tablist の子は tab / presentation、面板は tabpanel
        String contractDetail = read("templates/contract/detail.html");
        assertTrue(contractDetail.contains("role=\"tab\" id=\"dr-tab-complaints\"")
                        && contractDetail.contains("role=\"tabpanel\" id=\"dr-panel\""),
                "派遣記録タブのロールが消えています");

        // 進捗バーに名前と値
        assertTrue(read("templates/lifecycle/detail.html")
                        .contains("role=\"progressbar\" id=\"progressBar\"")
                && read("templates/lifecycle/detail.html").contains("aria-valuenow"),
                "進捗バーの名前・値が消えています");
        assertTrue(read("static/js/modules/asset-accounts.js").contains("aria-valuenow=\"${usagePercent}\""),
                "ライセンス席の進捗バーの値が消えています");

        // コントラスト: 左ナビ2段目と請求書印刷の灰色文字
        assertTrue(read("static/css/common.css").contains(".sidebar .text-secondary"),
                "左ナビのコントラスト補正が消えています");
        assertTrue(read("templates/invoice/print.html").contains(".item-detail { font-size: 13px; color: #595959; }"),
                "請求書印刷の明細色が AA 未満に戻っています");
    }

    @Test
    void a11yキーが四言語にある() throws Exception {
        List<String> keys = List.of("a11y.send", "a11y.add", "a11y.action", "a11y.input",
                "a11y.select", "a11y.textarea", "a11y.fileSelect", "a11y.progress",
                "a11y.periodStart", "a11y.periodEnd", "a11y.candidateDate", "a11y.selectAll",
                "a11y.fiscalYear", "a11y.asOf", "a11y.breakStart", "a11y.breakEnd");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = read(bundle);
            for (String key : keys) {
                assertTrue(messages.contains("\n" + key + "="), bundle + " に " + key + " がありません");
            }
        }
    }
}
