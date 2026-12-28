package com.ses.crm;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** T051 L1: CRM画面のモバイル横スクロールと失敗時ロールバック契約を確認する。 */
class CrmUiRegressionTest {
    @Test
    void leadAndOpportunityScreensContainResponsiveAndRollbackContracts() throws Exception {
        String leads = read("templates/crm/leads.html");
        String opportunities = read("templates/crm/opportunities.html");
        String js = read("static/js/modules/crm-opportunities.js");
        String leadJs = read("static/js/modules/crm-leads.js");
        String kpi = read("templates/crm/kpi.html");
        String kpiJs = read("static/js/modules/crm-kpi.js");
        assertTrue(leads.contains("viewport") || read("templates/layout/base.html").contains("viewport"));
        assertTrue(opportunities.contains("overflow-x:auto"));
        assertTrue(js.contains("rollbackOpportunityCard") && js.contains("dataTransfer"));
        assertTrue(leadJs.contains("crm.lead.duplicateConfirmText")
                && read("messages.properties").contains("crm.lead.duplicateConfirmText=自動統合は行いません"));
        // #1555: 編集の状態選択肢に「転換済」を入れない（転換操作だけが付ける）。
        assertTrue(leadJs.contains("current === '対応中' ? ['対応中', '破棄']"));
        assertFalse(leadJs.contains("['対応中', '転換済', '破棄']"));
        assertTrue(kpi.contains("kpi-opportunity-forecast") && kpi.contains("kpi-stage-body"));
        assertTrue(kpiJs.contains("/api/crm/opportunities/kpi") && kpiJs.contains("proposalAmount"));
        assertTrue(leads.contains("lead-owner") && opportunities.contains("opportunity-owner"));
        assertTrue(read("templates/customer/detail.html").contains("act-contact") && read("templates/customer/detail.html").contains("contact-roles"));
        assertTrue(kpi.contains("crm.kpi.owner") && kpiJs.contains("/crm/opportunities?stage="));
    }

// #256: 日本語バンドルのCRM KPI見出し・列名に英語混じりの文言を残さない。
    @Test
    void crmKpiJapaneseLabelsAreJapanese() throws Exception {
        java.util.Properties messages = new java.util.Properties();
        try (var in = new ClassPathResource("messages.properties").getInputStream();
             var reader = new java.io.InputStreamReader(in, StandardCharsets.UTF_8)) {
            messages.load(reader);
        }
        assertEquals("予測（別系列）", messages.getProperty("crm.kpi.forecast.title"));
        assertEquals("商機の予測", messages.getProperty("crm.kpi.forecast.opportunity"));
        assertEquals("提案の予測", messages.getProperty("crm.kpi.forecast.proposal"));
        assertEquals("ステージ別商機", messages.getProperty("crm.kpi.stage.title"));
        assertEquals("獲得経路別ROI", messages.getProperty("crm.kpi.source.title"));
        assertEquals("商機かんばんへ戻る", messages.getProperty("crm.kpi.back"));
        assertEquals("リード", messages.getProperty("crm.kpi.lead"));
        assertEquals("ステージ", messages.getProperty("crm.kpi.stage"));
        assertEquals("加重予測", messages.getProperty("crm.kpi.weighted"));
        messages.stringPropertyNames().stream()
                .filter(key -> key.startsWith("crm.kpi."))
                .forEach(key -> assertFalse(messages.getProperty(key).matches(".*(?i)(forecast|stage|source|lead|kanban).*"),
                        key + "=" + messages.getProperty(key)));
    }

    // #543: 失注理由はwindow.promptではなくSwalの必須入力で受け取り、キャンセル時はカードを戻す。
    @Test
    void lostReasonUsesInPageModalInsteadOfWindowPrompt() throws Exception {
        String js = read("static/js/modules/crm-opportunities.js");
        assertFalse(js.contains("window.prompt"), "ブラウザ標準のpromptを使わない");
        assertTrue(js.contains("function promptOpportunityLostReason") && js.contains("input: 'textarea'")
                && js.contains("error.opportunity.lostReasonRequired"));
        assertTrue(js.contains("if (reason == null) { rollbackOpportunityCard(card, from, to); return; }"));
    }

    // #573: 英語表示でもステージ名・未割当・不明を日本語のまま出さない。
    @Test
    void crmKpiSystemLabelsAreLocalized() throws Exception {
        String kpiJs = read("static/js/modules/crm-kpi.js");
        assertTrue(kpiJs.contains("SES.i18n.e('opportunityStage', s.stage)"));
        assertTrue(kpiJs.contains("crm.opportunity.unassigned"));
        assertTrue(kpiJs.contains("crm.kpi.unknown"));
        assertTrue(kpiJs.contains("crm.kpi.notEntered"));
        assertFalse(kpiJs.contains("SES.escapeHtml(s.stage)"));
        assertFalse(kpiJs.contains("SES.escapeHtml(o.ownerName"));
        for (String bundle : java.util.List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = read(bundle);
            assertTrue(messages.contains("crm.kpi.unknown="), bundle);
            assertTrue(messages.contains("crm.kpi.notEntered="), bundle);
            assertTrue(messages.contains("enum.opportunityStage.prospect="), bundle);
        }
        assertTrue(read("messages_en.properties").contains("crm.kpi.unknown=Unknown"));
    }

    private String read(String path) throws Exception {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }
}
