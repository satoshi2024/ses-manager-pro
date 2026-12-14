package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #520: 顧客登録・活動記録の入力エラー(400)を「通信エラー」と誤表示せず、項目別の文言を出す。 */
class Issue520CustomerSaveErrorUiContractTest {

    private static String section(String js, String functionName) {
        int start = js.indexOf("function " + functionName);
        assertThat(start).as(functionName).isGreaterThanOrEqualTo(0);
        return js.substring(start, js.indexOf("\n}", start));
    }

    @Test
    void 保存失敗は応答の文言を優先して出す() throws Exception {
        String customer = new ClassPathResource("static/js/modules/customer.js")
                .getContentAsString(StandardCharsets.UTF_8);
        String detail = new ClassPathResource("static/js/modules/customer-detail.js")
                .getContentAsString(StandardCharsets.UTF_8);
        for (String fn : new String[]{section(customer, "saveCustomer"), section(detail, "saveActivity")}) {
            assertThat(fn).contains("Toast.error((err.responseJSON && err.responseJSON.message) || SES.i18n.t('error.networkError'))")
                    .doesNotContain("Toast.error(SES.i18n.t('error.networkError'))");
        }
        // 会社名必須の確認も日本語の直書きをやめる
        assertThat(section(customer, "saveCustomer")).doesNotContain("'会社名は必須です。'");
    }

    @Test
    void 入力欄に最大文字数を設定する() throws Exception {
        String list = new ClassPathResource("templates/customer/list.html").getContentAsString(StandardCharsets.UTF_8);
        String detail = new ClassPathResource("templates/customer/detail.html").getContentAsString(StandardCharsets.UTF_8);
        assertThat(list).containsPattern("id=\"cust-companyName\"[^>]*maxlength=\"100\"");
        assertThat(detail).containsPattern("id=\"act-title\"[^>]*maxlength=\"200\"");
    }
}
