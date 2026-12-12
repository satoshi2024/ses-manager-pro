package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #181 見積の確認ダイアログのボタンi18n化・削除対象表示の回帰テスト。 */
class QuotationIssue181UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }


    @Test
    void 削除と受注の確認ダイアログはボタン文言をi18n化し削除対象を表示する() throws Exception {
        String js = read("static/js/modules/quotation.js");
        // 受注確認
        assertThat(js).contains("confirmButtonText: SES.i18n.t('quotation.btn.win'");
        // 削除確認: 対象（見積番号・件名）と取り消し不可の明示、削除/キャンセルボタン
        assertThat(js).contains("quotation.confirm.deleteTarget", "quotation.confirm.delete",
                "confirmButtonText: SES.i18n.t('common.btn.delete'",
                "cancelButtonText: SES.i18n.t('common.btn.cancel'");
        // SweetAlert2既定の英語ボタンに頼らない（全Swal.fireにconfirm/cancel文言がある）
        assertThat(js.split("Swal.fire").length - 1).isEqualTo(2);
        assertThat(js.split("confirmButtonText").length - 1).isEqualTo(2);
        assertThat(js.split("cancelButtonText").length - 1).isEqualTo(2);
        // 削除成功トースト
        assertThat(js).contains("common.msg.deleteSuccess");
    }

}
