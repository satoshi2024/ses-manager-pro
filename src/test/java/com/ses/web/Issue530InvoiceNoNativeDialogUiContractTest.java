package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #530 請求・支払画面の入金追加・請求書生成・督促・BP支払の階層追加は、ブラウザ標準の alert / prompt / confirm を使わず
 * 画面内の他の通知と同じトースト / SweetAlert2 で表示することの回帰テスト。
 */
class Issue530InvoiceNoNativeDialogUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 請求画面のJSはブラウザ標準のダイアログを使わない() throws Exception {
        String js = read("static/js/modules/invoice.js");
        assertThat(js).doesNotContain("alert(", "prompt(", "confirm(");
        assertThat(js).contains("SES.toast.error(SES.i18n.t('invoice.payment.inputRequired'",
                "SES.toast.error(SES.i18n.t('invoice.reminder.sendFailed'",
                "SES.toast.success(SES.i18n.t('invoice.alert.generateSuccess'))");
    }

    @Test
    void 入金の入力不足は生成モーダル用ではない入金専用の文言を4言語で持つ() throws Exception {
        for (String bundle : new String[]{"messages", "messages_en", "messages_ko", "messages_zh_CN"}) {
            assertThat(read(bundle + ".properties"))
                    .contains("invoice.payment.inputRequired=", "invoice.reminder.sendFailed=");
        }
    }
}
