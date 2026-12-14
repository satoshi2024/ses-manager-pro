package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * スキルシート取込の確認画面の契約。読み取りに自信の無い値をそのまま確定させないこと。
 * （実ブラウザでの表示確認ではない。画面の文字列と処理の有無だけを確かめる。）
 */
class ResumeReviewUiContractTest {

    private static String read(String path) throws IOException {
        try (InputStream in = ResumeReviewUiContractTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void 雇用形態は既定値を入れず選ばせる() throws IOException {
        String html = read("templates/resume-ingestion/review.html");
        String js = read("static/js/modules/resume-ingestion.js");

        assertThat(html).contains("<option value=\"\" selected th:text=\"#{common.select}\"></option>")
                .doesNotContain("value=\"BP\" selected");
        assertThat(js).doesNotContain("employmentType || 'BP'")
                .contains("雇用形態を選んでください。");
    }

    @Test
    void 推定と補正の値は確認するまで確定できず原文と場所を見せる() throws IOException {
        String html = read("templates/resume-ingestion/review.html");
        String js = read("static/js/modules/resume-ingestion.js");

        assertThat(html).contains("id=\"ri-check-summary\"");
        assertThat(js).contains("'未読取'", "'推定'", "'補正'", "確認しました", "原文を入れる", "note.source", "note.raw")
                .contains("$('.ri-note-check').filter(function () { return !this.checked; })")
                .contains("notes: collectNotes(");
    }

    @Test
    void 注記の項目名をセレクタに組み込まない() throws IOException {
        String js = read("static/js/modules/resume-ingestion.js");

        // 解析結果由来の note.field に不正な値が入っても描画が止まらないよう、ID で引く
        assertThat(js).contains("row.status === '抽出中'")
                .contains("document.getElementById('rv-' + note.field)")
                // 抽出中の再解析ボタンは 10 分たったジョブだけに出す（押してもエラーになるため）
                .contains("isStaleParsing(row)")
                .contains("10 * 60 * 1000")
                .doesNotContain("$('#rv-' + note.field)");
    }

    @Test
    void アップロード拒否時はサーバーの理由を表示する() throws IOException {
        String js = read("static/js/modules/resume-ingestion.js");

        assertThat(js).contains("xhr.responseJSON.message")
                .doesNotContain("error: function () { Toast.error('アップロードに失敗しました。'); }");
    }

    @Test
    void 確認画面の文言はメッセージバンドルを通す() throws IOException {
        String html = read("templates/resume-ingestion/review.html");

        assertThat(html).contains("#{resumeIngestion.employmentTypeHint}")
                .doesNotContain("スキルシートからは読み取りません。確定の前に選んでください。")
                .doesNotContain(">選択してください<");
        for (String bundle : new String[] {"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(read(bundle)).as(bundle).contains("resumeIngestion.employmentTypeHint=")
                    .contains("resumeIngestion.japaneseLevel.native=")
                    .contains("resumeIngestion.reparseConfirm=");
        }
    }

    @Test
    void 再解析文言はAI前提でなく必須項目と参考注記が画面に反映されている() throws IOException {
        String html = read("templates/resume-ingestion/review.html");
        String js = read("static/js/modules/resume-ingestion.js");

        assertThat(html).contains("#{resumeIngestion.reparseConfirm}")
                .contains("<span class=\"text-danger\">*</span>")
                .contains("id=\"rv-skills-count\"")
                .contains("id=\"rv-careers-count\"")
                .contains("id=\"ri-confirm-hint\"");
        assertThat(js).doesNotContain("AIで再解析します")
                .contains("requiresConfirmation !== false")
                .contains("'参考'");
    }

    @Test
    void 一覧とレビュー画面のJS文言は表示言語の辞書を通す() throws IOException {
        // #549: ?lang=en でステータス・ボタン・注記・スキル/経歴ラベルが日本語のまま残らない
        String js = read("static/js/modules/resume-ingestion.js");
        String html = read("templates/resume-ingestion/review.html");

        assertThat(js).contains("SES.escapeHtml(statusLabel(row.status))")
                .contains("'common.page.totalCount'")
                .contains("fieldLabel('projectName')")
                .doesNotContain("全${total}件")
                .doesNotContain("SES.escapeHtml(row.status)")
                .doesNotContain("<label class=\"small text-muted\">プロジェクト名</label>");
        assertThat(html).contains("th:text=\"#{resumeIngestion.js.filter.onlyCheck}\"");

        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("'(resumeIngestion\\.js\\.[A-Za-z.]+[A-Za-z])'").matcher(js);
        java.util.Set<String> keys = new java.util.TreeSet<>();
        while (m.find()) {
            keys.add(m.group(1));
        }
        for (String field : new String[] {"fullName", "name", "proficiency", "periodFrom", "periodTo", "projectName",
                "clientIndustry", "role", "techStack", "teamSize", "description"}) {
            keys.add("resumeIngestion.js.field." + field);
        }
        assertThat(keys).hasSizeGreaterThan(40);
        for (String bundle : new String[] {"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            String text = read(bundle);
            for (String key : keys) {
                assertThat(text).as(bundle + " " + key).contains("\n" + key + "=");
            }
        }
    }
}
