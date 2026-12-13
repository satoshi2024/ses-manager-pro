package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 外部要員在庫の削除・要員化確認ダイアログでキャンセルボタンが英語「Cancel」に
 * なる問題（#298）の回帰テスト。
 *
 * <p>現行 main では common.js が Swal.fire を包み、キャンセル文言の既定値を
 * i18n（common.btn.cancel）で与えるため、画面側で個別に上書きしないことが正しい。
 * 本テストは (1) bp-availability.js が英語文言で上書きしていないこと、
 * (2) common.js の既定 i18n ラッパーが存在すること、
 * (3) レイアウトで SweetAlert2 本体より後に common.js が読み込まれ
 * ラッパーが実際に適用される順序であることを固定する。</p>
 */
class BpAvailabilityCancelButtonIssue298Test {

    @Test
    void 削除と要員化の確認は共通のキャンセル文言i18nを使う() throws IOException {
        String js = Files.readString(Paths.get(
                "src/main/resources/static/js/modules/bp-availability.js"));
        assertTrue(js.contains("showCancelButton: true"), "キャンセルボタン付き確認が無い");
        assertFalse(js.contains("cancelButtonText: 'Cancel'"),
                "キャンセル文言を英語で上書きしている");
        assertFalse(js.contains("cancelButtonText: \"Cancel\""),
                "キャンセル文言を英語で上書きしている");

        String common = Files.readString(Paths.get("src/main/resources/static/js/common.js"));
        assertTrue(common.contains("_sesI18nWrapped"), "Swal 既定 i18n ラッパーが無い");
        assertTrue(common.contains("cancelButtonText: SES.i18n.t('common.btn.cancel'"),
                "キャンセル文言の既定 i18n が無い");

        String base = Files.readString(Paths.get("src/main/resources/templates/layout/base.html"));
        int swal = base.indexOf("sweetalert2.all.min.js");
        int commonJs = base.indexOf("/js/common.js");
        assertTrue(swal >= 0 && commonJs > swal,
                "common.js が SweetAlert2 より後に読み込まれていないとラッパーが適用されない");
    }
}
