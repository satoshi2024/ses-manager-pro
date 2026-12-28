package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #1563: 表示と入力欄の小さな不整合13件の契約。 */
class Issue1563UiContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of(path), StandardCharsets.UTF_8);
    }

    @Test
    void 顧客詳細は担当者保存と退職で基本情報も読み直す() throws Exception {
        String js = read("src/main/resources/static/js/modules/customer-detail.js");
        assertThat(js).contains("loadCrmContext(); loadCustomerInfo();");
        assertThat(js.split("loadCustomerInfo\\(\\);").length - 1).isGreaterThanOrEqualTo(3);
    }

    @Test
    void 顧客担当者は部署と役職を分け必須に印がある() throws Exception {
        String html = read("src/main/resources/templates/customer/detail.html");
        assertThat(html).contains("#{customer.contacts.departmentPosition}",
                "for=\"contact-name\"><span th:text=\"#{customer.contacts.name}\"",
                "for=\"contact-valid-from\"><span th:text=\"#{customer.contacts.validFrom}\"");
        String messages = read("src/main/resources/messages.properties");
        assertThat(messages).contains("customer.contacts.department=部署\n",
                "customer.contacts.departmentPosition=部署・役職");
    }

    @Test
    void 案件登録の顧客は必須の印とrequiredがある() throws Exception {
        String html = read("src/main/resources/templates/project/list.html");
        int label = html.indexOf("for=\"proj-customerId\"");
        assertThat(html.substring(label, label + 300)).contains("text-danger", "*");
        assertThat(html).contains("id=\"proj-customerId\" class=\"form-select form-select-dark bg-secondary text-white border-dark\" required");
    }

    @Test
    void 要求スキル行は枠内に収まり読み上げ名が番号で分かれる() throws Exception {
        String js = read("src/main/resources/static/js/modules/project.js");
        assertThat(js).contains("d-flex gap-2 mb-2 skill-row", "renumberProjectSkillRows()",
                "skill-remove", "project.skill.level");
        assertThat(js).doesNotContain("col-md-1 text-end\">\n                <button type=\"button\" class=\"btn btn-sm btn-outline-danger\" onclick=\"$(this).closest('.skill-row').remove()\"");
    }

    @Test
    void 規則マッチスコアは入力できない理由が書いてある() throws Exception {
        String html = read("src/main/resources/templates/proposal/kanban.html");
        assertThat(html).contains("id=\"prop-aiMatchScore\"", "readonly",
                "aria-describedby=\"prop-aiMatchScore-help\"", "#{proposal.aiMatchScore.help}");
    }

    @Test
    void かんばんの空表示はカード移動と差し戻しに追随する() throws Exception {
        String js = read("src/main/resources/static/js/modules/proposal-kanban.js");
        assertThat(js).contains("data-kanban-empty", "refreshKanbanEmptyState(newCol)",
                "refreshKanbanEmptyState(targetCol)", "data-kanban-load-failed");
    }

    @Test
    void 面談は実施方法と場所を分け押せる操作だけを出し成功を知らせる() throws Exception {
        String html = read("src/main/resources/templates/interview/list.html");
        assertThat(html).contains("for=\"iv-location-type\" th:text=\"#{interview.locationType}\"",
                "for=\"iv-location\" th:text=\"#{interview.location}\"",
                "id=\"iv-status-badge\" class=\"badge bg-secondary d-none ms-2\"");
        String js = read("src/main/resources/static/js/modules/interview.js");
        assertThat(js).contains("ADJUSTING: ['confirm', 'reschedule', 'cancel']",
                "CONFIRMED: ['reschedule', 'complete', 'no-show', 'cancel']",
                "Toast.success(t('interview.done.' + action))");
    }

    @Test
    void 段階案内は進む先の段階名を出す() throws Exception {
        String js = read("src/main/resources/static/js/modules/interview.js");
        assertThat(js).contains("SES.i18n.t('interview.stagePrompt', [stageLabel])",
                "SES.i18n.e('proposalStatus', '一次面接')", "t('candidate.stage.firstInterview')");
        assertThat(read("src/main/resources/messages.properties"))
                .contains("interview.stagePrompt=段階を「{0}」へ進めますか？");
    }

    @Test
    void crmKpiの失注理由と獲得経路に列見出しがある() throws Exception {
        String html = read("src/main/resources/templates/crm/kpi.html");
        assertThat(html).contains("#{crm.kpi.lost.title}", "#{crm.kpi.count}", "#{crm.kpi.amount}",
                "#{crm.kpi.source}", "#{crm.kpi.convertedLead}", "#{crm.kpi.roiRate}");
    }

    @Test
    void 請求書の絞り込みは顧客と状態の見出しが見える() throws Exception {
        String html = read("src/main/resources/templates/invoice/list.html");
        assertThat(html).contains("for=\"invoiceCustomerFilter\"", "for=\"invoiceStatusFilter\"",
                "for=\"bpPaymentStatusFilter\"");
    }

    @Test
    void 管理会計は0件と絞り込みの先頭が他画面と同じ文言() throws Exception {
        String html = read("src/main/resources/templates/management-accounting/index.html");
        assertThat(html).doesNotContain("<option value=\"\">—</option>");
        assertThat(html.split("#\\{common.all\\}").length - 1).isGreaterThanOrEqualTo(6);
        String js = read("src/main/resources/static/js/modules/management-accounting.js");
        assertThat(js).contains("t('common.all', 'すべて')", "t('common.noData', 'データがありません')");
        assertThat(js).doesNotContain("colspan=\"8\" class=\"text-center text-muted\">—</td>");
    }
}
