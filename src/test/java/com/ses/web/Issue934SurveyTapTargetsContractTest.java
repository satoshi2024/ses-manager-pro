package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #934: サーベイ回答の押せる範囲の守衛。
 *
 * <ul>
 *   <li>1〜5の選択肢はボタン状ラベル全体が押せる範囲（各44px以上・間隔8px）</li>
 *   <li>同意チェックはラベル全体が高さ44px以上で、id は従来どおり survey-consent</li>
 *   <li>一覧の1件はタイトル・状態・期間を行に分ける</li>
 *   <li>name・value・checked・送信値の組み立ては従来どおり（送信値・JS処理不変）</li>
 * </ul>
 *
 * <p>実際の描画寸法はブラウザ検証が必要なため、ここでは JS／CSS 上の
 * マークアップと寸法指定という土台の契約だけを固定する。</p>
 */
class Issue934SurveyTapTargetsContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    private static void assertBefore(String content, String a, String b) {
        int ia = content.indexOf(a);
        int ib = content.indexOf(b);
        assertThat(ia).as("存在すること: %s", a).isGreaterThanOrEqualTo(0);
        assertThat(ib).as("存在すること: %s", b).isGreaterThanOrEqualTo(0);
        assertThat(ia).as("%s が %s より前にあること", a, b).isLessThan(ib);
    }

    @Test
    void 選択肢はボタン状ラベル全体が44px以上_934() throws IOException {
        String js = read("static/js/modules/my-surveys.js");
        assertThat(js).contains(
                "<label class=\"survey-scale-option\">"
                        + "<input class=\"form-check-input\" type=\"radio\" name=\"q-${SES.escapeHtml(q.key)}\""
                        + " value=\"${v}\" ${String(current) === String(v) ? 'checked' : ''}>"
                        + "<span>${v}</span></label>",
                "<div class=\"survey-scale-options mt-2\">${opts}</div>")
                .doesNotContain("<label class=\"me-2\">");

        String css = read("static/css/common.css");
        String block = css.substring(css.indexOf("サーベイ回答（#934）"),
                css.indexOf("ヘッダー右上: アイコン間"));
        assertThat(block).contains(
                ".survey-scale-options",
                "gap: 0.5rem;",
                ".survey-scale-option",
                "min-width: 44px;",
                "min-height: 44px;",
                ".survey-scale-option:has(.form-check-input:checked)",
                ".survey-scale-option:focus-within");
    }

    @Test
    void 同意チェックはラベル全体が44px以上_934() throws IOException {
        String js = read("static/js/modules/my-surveys.js");
        assertThat(js).contains(
                "<label class=\"survey-consent mb-3\" for=\"survey-consent\">",
                "<input class=\"form-check-input\" type=\"checkbox\" id=\"survey-consent\">",
                "my.survey.consent")
                .doesNotContain("form-check-label");

        String css = read("static/css/common.css");
        String block = css.substring(css.indexOf("サーベイ回答（#934）"),
                css.indexOf("ヘッダー右上: アイコン間"));
        assertThat(block).contains(
                ".survey-consent",
                "width: 100%;",
                ".survey-consent .form-check-input",
                "width: 1.75rem;",
                "height: 1.75rem;",
                ".survey-submit-btn");
        // .survey-consent 自体の min-height:44px（選択肢側の指定と取り違えない）
        String consent = block.substring(block.indexOf(".survey-consent {"),
                block.indexOf(".survey-consent .form-check-input"));
        assertThat(consent).contains("min-height: 44px;", "cursor: pointer;");
    }

    @Test
    void 一覧の1件はタイトル状態期間を行分けする_934() throws IOException {
        String js = read("static/js/modules/my-surveys.js");
        String render = js.substring(js.indexOf("function renderCampaigns"),
                js.indexOf("function openCampaign"));
        assertBefore(render, "survey-campaign-title", "survey-campaign-status");
        assertBefore(render, "survey-campaign-status", "survey-campaign-period");
        // 状態バッジはタイトル行に同居させない（ms-2 の横並びに戻さない）
        assertThat(render).doesNotContain("ms-2");
        assertThat(render).contains("my.survey.answered", "my.survey.unanswered",
                "c.periodFrom", "c.periodTo");
    }

    @Test
    void 未入力通知は全件列挙し同意も含め赤枠で示す_934追記() throws IOException {
        String js = read("static/js/modules/my-surveys.js");
        // 最初の1件だけではなく、未入力の必須設問を全件集める
        assertThat(js).contains(
                "const missingRows = [];",
                "const missingItems = [];",
                "missingItems.push((i + 1) + '. ' + (row.dataset.qtext || ''));",
                "row.classList.add('survey-question-missing');",
                "aria-invalid");
        // 同意チェック未入力も通知に含め、ラベルに赤枠を付ける
        assertThat(js).contains(
                "missingItems.push(SES.i18n.t('my.survey.consentRequiredItem'",
                "consentLabel.classList.add('survey-consent-missing');",
                "SES.i18n.t('my.survey.missingRequiredItems', missingItems.join(' / '))");
        // 入力された項目からは赤枠を外す
        assertThat(js).contains(
                "body.onchange",
                "row.classList.remove('survey-question-missing');",
                "consentLabel.classList.remove('survey-consent-missing');");
        // 旧来の「最初の1件だけ」の通知に戻さない
        assertThat(js).doesNotContain("let missingRow = null;");
        // 全件列挙が読めるよう文量に応じてトースト表示を延ばし、説明文を
        // aria-describedby で各未入力入力から参照できるようにする
        assertThat(js).contains(
                "const delay = Math.min(20000, Math.max(8000, message.length * 120));",
                "SES.toast.error(message, { delay: delay });",
                "summary.id = 'survey-missing-summary';",
                "el.setAttribute('aria-describedby', 'survey-missing-summary')",
                "r.removeAttribute('aria-describedby');");
        // スクロールとフォーカスが競合せず、動きを減らす設定にも追随する
        assertThat(js).contains(
                "window.matchMedia('(prefers-reduced-motion: reduce)').matches",
                "behavior: reduceMotion ? 'auto' : 'smooth'",
                "first.focus({ preventScroll: true });");
        // 共通トースト側が delay 引数を受け付ける
        String common = read("static/js/common.js");
        assertThat(common).contains(
                "error: function(message, options)",
                "const delay = typeof options === 'number' ? options",
                "new bootstrap.Toast(toastElement, { delay: delay })");

        String css = read("static/css/common.css");
        assertThat(css).contains(
                ".survey-question-missing,",
                ".survey-consent-missing {",
                "outline: 2px solid var(--accent-red);");

        // 新規キーは4言語すべてに実訳で存在する
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String messages = read(bundle);
            assertThat(messages).as(bundle)
                    .contains("my.survey.missingRequiredItems=", "my.survey.consentRequiredItem=");
        }
    }

    @Test
    void 送信値と送信処理は従来どおり_934() throws IOException {
        String js = read("static/js/modules/my-surveys.js");
        assertThat(js).contains(
                "const consentEl = document.getElementById('survey-consent');",
                "const consent = consentEl.checked;",
                "row.querySelector('input[type=\"radio\"]:checked')",
                "answerValue: radio ? Number(radio.value) : null,",
                "SES.api.post('/api/my/surveys/' + currentCampaign.campaignId + '/answers', { consent, answers })",
                "if (detail.consentFlag) document.getElementById('survey-consent').checked = true;");
    }
}
