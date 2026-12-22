package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #858 項目7 BP会社の基本契約名・締結日の入力UI回帰テスト。 */
class BpCompanyBasicContractIssue858UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 一覧と詳細の編集モーダルで基本契約を入力でき詳細に表示される() throws Exception {
        String js = read("static/js/modules/bp-company.js");
        String list = read("templates/bp-company/list.html");
        String detail = read("templates/bp-company/detail.html");

        for (String template : List.of(list, detail)) {
            assertThat(template).contains(
                    "id=\"formBasicContractName\"",
                    "id=\"formBasicContractDate\"",
                    "#{bpCompany.field.basicContractName}",
                    "#{bpCompany.field.basicContractDate}");
        }
        assertThat(detail).contains("id=\"detailBasicContractName\"", "id=\"detailBasicContractDate\"");
        assertThat(js).contains(
                "$('#formBasicContractName').val(c.basicContractName || '')",
                "$('#formBasicContractDate').val(c.basicContractDate || '')",
                "basicContractName: $('#formBasicContractName').val()",
                "basicContractDate: $('#formBasicContractDate').val() || null",
                "$('#detailBasicContractName').text(c.basicContractName || '-')",
                "$('#detailBasicContractDate').text(c.basicContractDate || '-')");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.field.basicContractName=",
                    "bpCompany.field.basicContractDate=",
                    "error.bpCompany.validation.basicContractNameTooLong=");
        }
    }
}
