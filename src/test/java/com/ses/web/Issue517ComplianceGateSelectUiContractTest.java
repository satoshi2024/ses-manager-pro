package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/** #517: 法令遵守ゲートの各タブは内部IDの手入力ではなく、一覧から名前・コード・版で選ばせる。 */
class Issue517ComplianceGateSelectUiContractTest {

    private static String js() throws Exception {
        return new ClassPathResource("static/js/modules/compliance-gate.js").getContentAsString(StandardCharsets.UTF_8);
    }

    @Test
    void 内部IDの手入力欄を出さない() throws Exception {
        String js = js();
        assertThat(js).doesNotContain("placeholder=\"拠点ID\"", "placeholder=\"ユーザーID\"",
                "placeholder=\"マッピングID\"", "placeholder=\"根拠文書ID\"", "placeholder=\"根拠版ID\"",
                "placeholder=\"グループID\"", "placeholder=\"種別ID\"", "placeholder=\"提出レビューID\"",
                "placeholder=\"対象者ID\"");
    }

    @Test
    void 各タブは既存の一覧APIから選択肢を作る() throws Exception {
        String js = js();
        assertThat(js).contains("gateSelectHtml('assignWorkplaceId'", "gateSelectHtml('assignUserId'",
                "gateSelectHtml('apprMappingId'", "gateSelectHtml('apprWorkplaceId'", "gateEvidencePickerHtml('appr')",
                "gateSelectHtml('extMappingId'", "gateSelectHtml('extGroupId'", "gateSelectHtml('extTypeId'",
                "gateSelectHtml('verSubmittedId'", "gateSelectHtml('verSubjectId'", "gateEvidencePickerHtml('ver')",
                "gateSelectHtml('activeMappingId'", "gateSelectHtml('historyMappingId'");
        assertThat(js).contains("'/api/compliance-gate/workplaces'", "'/api/compliance-gate/mappings'",
                "/requirement-groups`", "/external-reviews`", "'/api/compliance-gate/subjects'",
                "'/api/compliance-gate/reviewer-types'", "'/api/compliance-gate/evidence-picker'",
                "url: '/api/users'");
        // 根拠文書は文書と版を組で選び、送信時に分解する
        assertThat(js).contains("d.documentId + ':' + d.versionId", "evidenceDocumentId: evidence.documentId");
        // datalist は使わず共通の候補表示を使う（CLAUDE.md）
        assertThat(js).doesNotContain("<datalist").contains("SES.autocomplete.attach(document.getElementById('verMethod')");
    }

    @Test
    void 承認イベントIDは直前の承認から補完しマッピング一覧から履歴を開ける() throws Exception {
        String js = js();
        assertThat(js).contains("gateSelectHtml('activeApprovalId'", "/approval-events`",
                "gateLastApprovalByMapping[body.mappingId] = res.data.id;",
                "const remembered = gateLastApprovalByMapping[Number($(this).val())];",
                "onclick=\"openMappingHistory(${r.id})\"", "bootstrap.Tab.getOrCreateInstance(tab).show();");
    }
}
