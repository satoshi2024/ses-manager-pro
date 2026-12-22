package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * API 4xx でエラートーストが2つ出ないことの回帰テスト（#177）。
 * 方針: 画面側（error/.fail）が直前に通知済みなら共通ハンドラは重ねず、
 * 画面が通知しなければ共通ハンドラがサーバー文言を出す（0回にしない）。
 * 同一文言の重複は表示中（3秒）は1つに抑える。SweetAlert 形式で画面側が
 * 通知していた画面は、共通ハンドラへ寄せて二重表示をなくす。
 */
class ApiErrorToastDedupeUiTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    @Test
    @DisplayName("共通ハンドラは画面通知済みなら重ねず、同一文言は表示中1つに抑える")
    void commonHandler_doesNotDuplicateScreenToast() throws Exception {
        String common = read("static/js/common.js");
        assertThat(common).contains("_lastErrorAt")
                // 抑止期間はそのトーストの delay（既定3秒、延長指定時はその長さ）
                .contains("message === this._lastErrorMessage")
                .contains("now - this._lastErrorAt < this._lastErrorDelay")
                .contains("Date.now() - (SES.toast._lastErrorAt || 0) < 500");
        // #383: 画面が dialog の中に理由を示す要求は、共通ハンドラのトーストを重ねない
        assertThat(common).contains("this.sesErrorHandledByScreen === true");
    }

    @Test
    @DisplayName("SweetAlert形式で画面側通知していた画面は共通ハンドラに寄せている")
    void swalScreens_relyOnCommonHandler() throws Exception {
        String staffing = read("static/js/modules/staffing.js");
        assertThat(staffing).doesNotContain("const msg = (xhr.responseJSON");
        String sales = read("static/js/sales-performance.js");
        assertThat(sales).doesNotContain("Swal.fire('Error', 'データの取得に失敗しました', 'error')");
    }

    private static String read(String relative) throws Exception {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }
}
