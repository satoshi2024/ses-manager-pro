package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #929: 日付・月・時刻の入力欄のカレンダーが画面の言語に従わず、
 * ブラウザの表示言語（報告者環境では中国語）で出る問題の契約テスト。
 *
 * <p>ブラウザ標準カレンダーは {@code lang} 属性では切り替わらないため、
 * {@code SES_LANG}（ポータルでは {@code <html lang>}）に追随する自前ピッカー
 * （{@code date-picker.js} / {@code date-picker.css}）へ全画面で差し替える。
 * 値は ISO 形式のまま保持し、送信値・JS からの読み書きは変えない。
 */
class Issue929DatePickerContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 共通レイアウトとポータルがピッカーを読み込む() throws IOException {
        String base = read("templates/layout/base.html");
        assertThat(base).contains("@{/css/date-picker.css}", "@{/js/date-picker.js}");
        // SES_LANG（i18n.js）より後に読み込む
        assertThat(base.indexOf("/js/i18n.js")).isLessThan(base.indexOf("/js/date-picker.js"));

        for (String portal : List.of("templates/portal/bp/index.html",
                "templates/portal/customer/index.html")) {
            String html = read(portal);
            assertThat(html).as(portal).contains(
                    "@{/css/date-picker.css}", "@{/js/date-picker.js}",
                    "'datePicker.today'", "'datePicker.clear'", "'datePicker.invalid'");
            // PORTAL_MESSAGES 定義より後に読み込む
            assertThat(html.indexOf("window.PORTAL_MESSAGES"))
                    .isLessThan(html.indexOf("/js/date-picker.js"));
        }
    }

    @Test
    void ピッカーは画面言語で描き動的追加にも追随する() throws IOException {
        String js = read("static/js/date-picker.js");
        // 画面の言語（SES_LANG、無ければ html lang）を Intl に渡す
        assertThat(js).contains("window.SES_LANG", "document.documentElement.lang",
                "Intl.DateTimeFormat(lang()");
        // date/month/time/datetime-local 全種を対象にし、JS生成の入力欄にも追随する
        assertThat(js).contains("'date', 'month', 'time', 'datetime-local'",
                "MutationObserver");
        // 値は ISO 形式のまま。選択時は input/change を発火して既存リスナーへ届ける
        assertThat(js).contains("new Event('input'", "new Event('change'");
        // min/max を尊重し、手入力は正規化・不正は custom validity で止める
        assertThat(js).contains("getAttribute('min')", "getAttribute('max')",
                "setCustomValidity");
        String css = read("static/css/date-picker.css");
        assertThat(css).contains(".ses-date-picker", ".ses-date-input");
    }

    @Test
    void 文言キーが4言語に揃う() throws IOException {
        List<String> keys = List.of("today", "clear", "prevMonth", "nextMonth",
                "prevYear", "nextYear", "open", "hour", "minute", "invalid");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String text = read(bundle);
            for (String key : keys) {
                assertThat(text).as(bundle + " datePicker." + key)
                        .contains("\ndatePicker." + key + "=");
            }
        }
    }

    @Test
    void 日時整形の言語無指定が残っていない() throws IOException {
        // #929 関連: 言語を指定しない日時整形はブラウザの言語の書式になる
        for (String module : List.of("static/js/modules/acceptance.js",
                "static/js/modules/availability-calendar.js",
                "static/js/modules/user-security.js",
                "static/js/modules/user-break-glass.js")) {
            assertThat(read(module)).as(module)
                    .doesNotContain(".toLocaleString()", ".toLocaleDateString()");
        }
    }

    @Test
    void serviceWorkerのshellにピッカー資産が入り版が上がっている() throws IOException {
        String worker = read("static/service-worker.js");
        assertThat(worker).contains("'/css/date-picker.css'", "'/js/date-picker.js'",
                "const CACHE_NAME = CACHE_PREFIX + 'v11'");
    }
}
