package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** BP会社一覧・詳細の事業体区分／ステータス表示名と仮登録optionの回帰テスト。 */
class BpCompanyLabelUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 仮登録optionはフィルタとモーダルで重複せずidはモーダル側だけにある() throws Exception {
        String list = read("templates/bp-company/list.html");

        // id 重複があると getElementById がフィルタ側を掴み、モーダルの表示切替が効かない
        assertThat(list.split("id=\"formEntityTypeProvisional\"", -1)).hasSize(2);
        // フィルタ側の仮登録option（idなし・表示）は残る
        assertThat(list).contains("<option value=\"PROVISIONAL\" th:text=\"#{bpCompany.entityType.PROVISIONAL}\">仮登録 (未移行)</option>");
        // モーダル側は hidden で残る
        assertThat(list).contains(
                "<option value=\"PROVISIONAL\" id=\"formEntityTypeProvisional\" hidden th:text=\"#{bpCompany.entityType.PROVISIONAL}\">仮登録 (未移行)</option>");
    }

    @Test
    void 事業体区分とステータスは生コードではなく表示名で出す() throws Exception {
        String js = read("static/js/modules/bp-company.js");

        assertThat(js).contains(
                        "const entityLabel = bpEntityTypeLabel(c.entityType);",
                        "FREELANCE: 'フリーランス'",
                        "PROVISIONAL: '仮登録 (未移行)'",
                        "INACTIVE: '停止中'",
                        "bpCompany.entityType.",
                        "bpCompany.status.")
                // 旧実装（CORPORATE/INDIVIDUAL 以外はすべてフリーランス）が残っていないこと
                .doesNotContain("c.entityType === 'INDIVIDUAL' ? '個人事業主' : 'フリーランス'");

        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "bpCompany.entityType.CORPORATE=",
                    "bpCompany.entityType.INDIVIDUAL=",
                    "bpCompany.entityType.FREELANCE=",
                    "bpCompany.entityType.PROVISIONAL=",
                    "bpCompany.status.ACTIVE=",
                    "bpCompany.status.INACTIVE=",
                    "bpCompany.status.SUSPENDED=");
        }
        assertThat(read("messages.properties")).contains(
                "bpCompany.entityType.FREELANCE=フリーランス",
                "bpCompany.entityType.PROVISIONAL=仮登録 (未移行)",
                "bpCompany.status.INACTIVE=停止中");
    }
}
