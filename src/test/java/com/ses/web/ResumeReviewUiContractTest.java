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

        assertThat(html).contains("<option value=\"\" selected>選択してください</option>")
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
}
