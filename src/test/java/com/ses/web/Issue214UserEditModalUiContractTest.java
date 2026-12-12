package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #214: ユーザー編集時はモーダル見出し・保存ボタンを編集用文言にする。 */
class Issue214UserEditModalUiContractTest {
    @Test
    void editUserSwitchesModalLabels() throws Exception {
        String js = new ClassPathResource("static/js/modules/user.js").getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("user.modal.editTitle").contains("user.btn.update");
        String html = new ClassPathResource("templates/user/list.html").getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"user-modal-title-text\"").contains("id=\"user-save-button-text\"")
                .contains("user.modal.title").contains("user.btn.register");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(new ClassPathResource(bundle).getContentAsString(StandardCharsets.UTF_8))
                    .as(bundle).contains("user.modal.editTitle=").contains("user.btn.update=");
        }
    }
}
