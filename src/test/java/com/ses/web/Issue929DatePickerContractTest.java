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
                "prevYear", "nextYear", "open", "hour", "minute", "invalid",
                "second", "outOfRange", "stepMismatch",
                "dialogDate", "dialogMonth", "dialogTime", "dialogDatetime");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String text = read(bundle);
            for (String key : keys) {
                assertThat(text).as(bundle + " datePicker." + key)
                        .contains("\ndatePicker." + key + "=");
            }
        }
        // ポータルは PORTAL_MESSAGES へ明示列挙するため、新キーも両画面に要る
        for (String portal : List.of("templates/portal/bp/index.html",
                "templates/portal/customer/index.html")) {
            String html = read(portal);
            for (String key : keys) {
                assertThat(html).as(portal + " datePicker." + key)
                        .contains("'datePicker." + key + "'");
            }
        }
    }

    @Test
    void FALLBACKのinvalid例示がバンドルと一致する() throws IOException {
        // FALLBACK（メッセージ未注入時の控え）と messages*.properties の
        // invalid 文言がずれると、画面により例示の有無が変わる
        String js = read("static/js/date-picker.js");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String invalid = read(bundle).lines()
                    .filter(line -> line.startsWith("datePicker.invalid="))
                    .findFirst().orElseThrow()
                    .substring("datePicker.invalid=".length());
            assertThat(js).as(bundle).contains(invalid);
        }
    }

    @Test
    void 手入力検証がEnter送信JS保存Swal確定の全経路に効く() throws IOException {
        String js = read("static/js/date-picker.js");
        // blur だけでなくキャプチャ段階で正規化・検証し、読む側より先に効かせる
        assertThat(js).contains(
                "document.addEventListener('keydown', onKeydownCapture, true)",
                "document.addEventListener('click', onClickCapture, true)",
                "document.addEventListener('submit', onSubmitCapture, true)",
                "applyNormalization", "reportValidity", "aria-invalid");
        // Enter 不正・Swal 確定不正は止める。Swal 内（input:'date' / html 内
        // datetime-local）も除外しない
        assertThat(js).contains("closest('.swal2-confirm')", "closest('.swal2-container')");
        // blur 正規化は値が変わり検証も通った場合だけ input/change を両方発火する
        assertThat(js).contains("var changed = input.value !== normalized",
                "if (changed && !error) fireInputChange(input)",
                "new Event('input'", "new Event('change'");
        // Swal の validator / preConfirm 側でも normalize で判定する（二重の守り）
        for (String module : List.of("static/js/modules/contract.js",
                "static/js/modules/invoice.js",
                "static/js/modules/my-certification-learning-skill-gap.js")) {
            assertThat(read(module)).as(module)
                    .contains("SesDatePicker.normalize('date', value)");
        }
        assertThat(read("static/js/modules/contract-compliance.js"))
                .contains("SesDatePicker.normalize('datetime-local'");
    }

    @Test
    void 手入力changeは正規化してから既存ハンドラへ1回だけ届く() throws IOException {
        String js = read("static/js/date-picker.js");
        // change は blur より先に月切替等の既存ハンドラへ届くため、
        // document キャプチャで正規化・検証してから配信する。
        // 未正規化・不正の元の change は止め、正規化後の change だけを
        // 1回流して二重・不正な API 呼び出しを防ぐ
        assertThat(js).contains(
                "document.addEventListener('change', onChangeCapture, true)",
                "function onChangeCapture", "e.stopImmediatePropagation()",
                "firedChangeEvents");
        // 範囲外・step 不一致の値は blur・Enter 等の経路でも
        // change で既存ハンドラへ届けない
        assertThat(js).contains("if (changed && !error) fireInputChange(input)");
    }

    @Test
    void スマホ数字キーパッド向けに区切りなし入力を受ける() throws IOException {
        String js = read("static/js/date-picker.js");
        // inputmode="numeric" のキーパッドには : や T が無いため、
        // time=HHmm、datetime-local=yyyyMMddHHmm 等の連続数字を受ける
        assertThat(js).contains("inputmode', 'numeric'",
                "(\\d{4})(\\d{2})(\\d{2})(\\d{3,6})",
                "(\\d{1,2})(\\d{2})(?:(\\d{2}))?");
    }

    @Test
    void minMaxStepを確定と手入力の両方で検証する() throws IOException {
        String js = read("static/js/date-picker.js");
        // commit / blur / Enter / 送信 / Swal 確定が同じ validateValue に集約される
        assertThat(js).contains("function validateValue", "msg('outOfRange')",
                "msg('stepMismatch')", "getAttribute('step')");
        // 今日ボタンは範囲外で無効化、datetime の日セルは時刻込みで判定、
        // 時刻 OK も候補値の検証で無効化する
        assertThat(js).contains("today.disabled = !candidateValid",
                "function dayCandidate", "ok.disabled = !candidateValid");
    }

    @Test
    void 最小幅CSSがtext化後も効く() throws IOException {
        // #917 の最小幅は type="date" 等のセレクタだけだと、ピッカーの
        // type="text" 化で死ぬ。data-ses-picker-type の併記が要る
        for (String css : List.of("static/css/common.css", "static/portal/css/portal.css")) {
            String text = read(css);
            for (String type : List.of("date", "month", "time", "datetime-local")) {
                assertThat(text).as(css + " " + type)
                        .contains("input[data-ses-picker-type=\"" + type + "\"]");
            }
        }
        String common = read("static/css/common.css");
        assertThat(common).contains(
                "> input[data-ses-picker-type=\"date\"])",
                ".mobile-date-range > :is(input[type=\"date\"], input[data-ses-picker-type=\"date\"])");
    }

    @Test
    void Escapeはピッカーだけ閉じポップアップはモーダル内へ入る() throws IOException {
        String js = read("static/js/date-picker.js");
        assertThat(js).contains("e.key === 'Escape' && popup", "e.stopPropagation()");
        // フォーカストラップ内へ到達できるよう、入力欄がモーダル・Swal 内なら
        // ポップアップもその中へ append する
        assertThat(js).contains("input.closest('.swal2-container')",
                "input.closest('.modal')");
    }

    @Test
    void 再描画でフォーカスとrovingとariaを保つ() throws IOException {
        String js = read("static/js/date-picker.js");
        assertThat(js).contains(
                "aria-haspopup", "aria-controls",
                "dataset.dpKey", "activeKey", "tabIndex",
                "function moveDayFocus", "'dialogDate'");
        // #1233: textbox には aria-expanded を付けられない（axe aria-allowed-attr）
        assertThat(js).doesNotContain("setAttribute('aria-expanded'");
        // ポップアップの aria-label は「開く」動作名ではなく選択対象を示す
        assertThat(js).doesNotContain("popup.setAttribute('aria-label', msg('open'))");
    }

    @Test
    void 秒と小さい年を保持する() throws IOException {
        String js = read("static/js/date-picker.js");
        // 秒は :00 でも落とさず、秒セレクトでも保持する
        assertThat(js).contains("m[3] ? +m[3] : null", "ses-dp-second", "msg('second')");
        // 年は 4 桁 pad し、0〜99 年の 1900 年代写像を setFullYear で避ける
        assertThat(js).contains("function padYear", "setFullYear");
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
        assertThat(worker).contains("'/css/date-picker.css'", "'/js/date-picker.js'");
        // cache名は版+shell資産ハッシュ（MB-26）。ハッシュの照合はPwaAssetContractTestが行う。
        assertThat(worker).containsPattern("const CACHE_NAME = CACHE_PREFIX \\+ 'v\\d+-[0-9a-f]{12}'");
    }
}
