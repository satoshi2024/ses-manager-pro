package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #216: 新規登録モーダルのロール初期値は管理者ではなく未選択（選択必須）。 */
class Issue216UserRoleDefaultUiContractTest {
    @Test
    void roleSelectStartsUnselectedAndIsRequired() throws Exception {
        String html = new ClassPathResource("templates/user/list.html").getContentAsString(StandardCharsets.UTF_8);
        int select = html.indexOf("id=\"user-role\"");
        String roleSelect = html.substring(select, html.indexOf("</select>", select));
        assertThat(roleSelect).startsWith("id=\"user-role\"")
                .contains("required")
                .contains("<option value=\"\"");
        assertThat(roleSelect.indexOf("<option value=\"\""))
                .isLessThan(roleSelect.indexOf("<option value=\"管理者\""));
        String js = new ClassPathResource("static/js/modules/user.js").getContentAsString(StandardCharsets.UTF_8);
        assertThat(js).contains("user.msg.roleRequired");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(new ClassPathResource(bundle).getContentAsString(StandardCharsets.UTF_8))
                    .as(bundle).contains("user.msg.roleRequired=");
        }
    }
}
