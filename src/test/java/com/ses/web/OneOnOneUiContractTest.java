package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** 1on1管理画面の契約（実ブラウザでの表示確認ではない）。 */
class OneOnOneUiContractTest {

    private static String read(String path) throws IOException {
        try (InputStream in = OneOnOneUiContractTest.class.getClassLoader().getResourceAsStream(path)) {
            assertThat(in).as(path).isNotNull();
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void 詳細を開くとモーダルを表示する() throws IOException {
        String js = read("static/js/modules/one-on-one-management.js");
        String html = read("templates/one-on-ones/index.html");

        assertThat(html).contains("id=\"detailModal\"");
        assertThat(js).contains("bootstrap.Modal.getOrCreateInstance(document.getElementById('detailModal')).show()");
    }

    @Test
    void 取消は申請と日程確定のみ表示し確認後に実行して完了トーストを出す() throws IOException {
        String js = read("static/js/modules/one-on-one-management.js");
        // #519: 取消済にも取消ボタンが出て、確認なし・固定理由で即時実行されていた
        assertThat(js).contains("const canCancel = r.status === '申請' || r.status === '日程確定';");
        assertThat(js).doesNotContain("'管理側取消'");
        assertThat(js).contains("function confirmCancelOneOnOne", "oneOnOne.cancelConfirm.title",
                "if (!result.isConfirmed) return;");
        assertThat(js).contains("oneOnOne.toast.scheduled", "oneOnOne.toast.completed",
                "oneOnOne.toast.cancelled", "oneOnOne.toast.privateSaved", "SES.toast.success(");
    }
}
