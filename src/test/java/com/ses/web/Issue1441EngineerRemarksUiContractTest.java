package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1441: 外部要員の要員化で {@code t_engineer.remarks} に保存した備考
 * （BP会社名・取込備考・未確定スキル確認待ちメモ）が要員詳細で読め、
 * 要員編集モーダルで編集・保存できることの画面契約。
 */
class Issue1441EngineerRemarksUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8)
                .replace("\r\n", "\n");
    }

    @Test
    void 要員詳細に備考の表示欄があり改行を保って出す() throws Exception {
        String html = read("templates/engineer/detail.html");
        String js = read("static/js/modules/engineer-detail.js");

        assertThat(html).contains("id=\"det-remarks\"");
        assertThat(html).contains("#{engineer.remarks}");
        // 改行入りの備考（BP会社名＋未確定スキル等）をそのまま読めるよう pre-wrap。
        assertThat(html).contains("white-space: pre-wrap");
        assertThat(js).contains("$('#det-remarks').text(eng.remarks || '-')");
    }

    @Test
    void 要員編集モーダルに備考欄があり読込と保存の両方に含まれる() throws Exception {
        String html = read("templates/engineer/list.html");
        String js = read("static/js/modules/engineer.js");

        assertThat(html).contains("id=\"eng-remarks\"");
        assertThat(html).contains("#{engineer.remarks}");
        assertThat(js).contains("$('#eng-remarks').val(eng.remarks || '')");
        assertThat(js).contains("remarks: $('#eng-remarks').val() || null");
    }
}
