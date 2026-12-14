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

    private String read(String path) throws Exception {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
    }
}
