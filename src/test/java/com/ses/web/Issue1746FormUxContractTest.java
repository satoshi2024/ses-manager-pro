package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #1746: 数値ID手入力・英語内部コード露出・ラベル欠落・戻るリンク不整合の画面契約。
 * 実ブラウザの描画確認ではなく、テンプレート・JS・文言キーの静的契約を固定する。
 */
class Issue1746FormUxContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");
    private static final List<String> BUNDLES = List.of(
            "messages.properties", "messages_en.properties",
            "messages_ko.properties", "messages_zh_CN.properties");

    private static String read(String path) throws IOException {
        return Files.readString(RESOURCES.resolve(path), StandardCharsets.UTF_8);
    }

    private static Properties bundle(String name) throws IOException {
        Properties properties = new Properties();
        try (var reader = Files.newBufferedReader(RESOURCES.resolve(name), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }

    @Test
    void 数値ID手入力は名前で選ぶ欄になっている() throws IOException {
        String certGap = read("templates/certification-learning-skill-gap/list.html");
        assertThat(certGap).contains("<select id=\"cert-gap-project\"")
                .doesNotContain("id=\"cert-gap-project\" class=\"form-control");
        assertThat(read("static/js/modules/certification-learning-skill-gap.js"))
                .contains("/api/autocomplete/project-options");

        String portal = read("templates/portal-admin/list.html");
        assertThat(portal).contains("<select class=\"form-select\" id=\"engineerLinkEngineerId\"")
                .doesNotContain("type=\"number\" class=\"form-control\" id=\"engineerLinkEngineerId\"");
        assertThat(read("static/js/modules/portal-admin.js"))
                .contains("/api/autocomplete/engineer-options");

        String lifecycle = read("templates/lifecycle/detail.html");
        assertThat(lifecycle).contains("<select class=\"form-select bg-dark border-secondary text-light\" id=\"waiveApprovalId\">")
                .doesNotContain("type=\"number\" class=\"form-control bg-dark border-secondary text-light\" id=\"waiveApprovalId\"");
        assertThat(read("static/js/modules/lifecycle.js")).contains("/waive-approvals");

        String comparison = read("templates/general-ledger/comparison.html");
        assertThat(comparison).contains("<input type=\"hidden\" id=\"cmpMapFreeeId\">")
                .doesNotContain("<input type=\"number\" id=\"cmpMapFreeeId\"");
        assertThat(read("static/js/modules/gl-comparison.js"))
                .contains("attachFreeeAccountSuggest").contains("SES.autocomplete.attach");
    }

    @Test
    void 英語内部コードは表示名で出す() throws IOException {
        String accounts = read("templates/asset/accounts.html");
        assertThat(accounts)
                .contains("#{asset.authType.SAML_OIDC}")
                .contains("#{asset.systemType.SAAS_MAIL}")
                .doesNotContain(">SAML_OIDC</option>")
                .doesNotContain("要員 (Engineer)")
                .doesNotContain("社内ユーザー (SysUser)");
        assertThat(read("templates/asset/list.html"))
                .doesNotContain("要員 (Engineer)")
                .doesNotContain("社内ユーザー (SysUser)");
        assertThat(read("static/js/modules/asset-accounts.js"))
                .contains("systemTypeLabel").contains("authTypeLabel");

        String accounting = read("static/js/modules/accounting-integration.js");
        assertThat(accounting).contains("internalCodeLabel(c.objectType, c.internalCode)")
                .contains("internalCodeLabel(m.objectType, m.internalCode)")
                .doesNotContain("${escapeHtml(c.internalCode || '-')}");
    }

    @Test
    void ラベルとボタン位置と文言が揃っている() throws IOException {
        String surveys = read("templates/surveys/index.html");
        // テンプレート作成はカードヘッダー（テーブル下部ではない）
        assertThat(surveys.indexOf("#{survey.newTemplate}"))
                .isLessThan(surveys.indexOf("id=\"template-body\""));
        assertThat(surveys).contains("<label for=\"template-key\"")
                .contains("<label for=\"template-title\"");
        assertThat(read("static/js/modules/survey-management.js"))
                .contains("q-field-key").contains("q-field-text").contains("q-field-type");

        for (String name : BUNDLES) {
            Properties bundle = bundle(name);
            assertThat(bundle.getProperty("invoice.alert.inputRequired"))
                    .as(name).doesNotContain("ID");
            assertThat(bundle.getProperty("asset.assign.engineerOption"))
                    .as(name).doesNotContain("Engineer)");
            assertThat(bundle.getProperty("asset.assign.userOption"))
                    .as(name).doesNotContain("SysUser");
            for (String key : List.of(
                    "asset.systemType.IDP", "asset.systemType.SAAS_MAIL",
                    "asset.systemType.SAAS_COLLAB", "asset.systemType.CLOUD_INFRA",
                    "asset.systemType.MDM", "asset.authType.SAML_OIDC",
                    "asset.authType.OAUTH2", "asset.authType.DIRECT_PROVISION",
                    "approval.backRequests", "accounting.internalCode.standard")) {
                assertThat(bundle.getProperty(key)).as(name + " " + key).isNotBlank();
            }
            assertThat(bundle.getProperty("asset.accounts.modal.systemTypePlaceholder"))
                    .as(name).isNull();
        }
    }

    @Test
    void 戻るリンクと見出し重複が解消されている() throws IOException {
        String security = read("templates/security/settings.html");
        assertThat(security.split("securitySettings.back", -1)).hasSize(2);

        String approvalDetail = read("templates/approval/detail.html");
        assertThat(approvalDetail).contains("id=\"approvalBackLink\"")
                .doesNotContain("履歴・comment");
        String approvalJs = read("static/js/modules/approval.js");
        assertThat(approvalJs).contains("?from=' + (approvalView() === 'mine' ? 'mine' : 'inbox')")
                .contains("approval.backRequests");

        assertThat(read("templates/layout/header.html"))
                .contains("<div class=\"h5 mb-0 text-white fw-bold page-title-header");
        assertThat(read("static/js/common.js")).contains("firstHeading");
        String dashboard = read("templates/dashboard/index.html");
        assertThat(dashboard).contains("<h1 class=\"h4 text-white fw-bold mb-1\">")
                .doesNotContain("<h2 class=\"text-white fw-bold");
    }
}
