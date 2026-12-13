package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #315 BP会社基本情報編集の回帰テスト。 */
class BpCompanyBasicInfoEditIssue315UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 一覧と詳細から編集できversion付きでPUTする() throws Exception {
        String js = read("static/js/modules/bp-company.js");
        String list = read("templates/bp-company/list.html");
        String detail = read("templates/bp-company/detail.html");

        assertThat(js).contains("openBpCompanyEditModal(${c.id})",
                "function openBpCompanyEditModal(id)",
                "data.version = Number($('#bpCompanyVersionHidden').val())",
                "type: editId ? 'PUT' : 'POST'",
                "bpCompany.msg.updated");
        assertThat(list).contains("id=\"bpCompanyVersionHidden\"");
        assertThat(detail).contains("openBpCompanyEditModal(document.getElementById('bpCompanyId').value)",
                "id=\"bpCompanyModal\"", "id=\"bpCompanyVersionHidden\"");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.edit.title=", "bpCompany.msg.updated=");
        }
    }
}
