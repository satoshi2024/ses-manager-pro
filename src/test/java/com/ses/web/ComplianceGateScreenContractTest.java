package com.ses.web;

import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;

import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Properties;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** #1019: 空のDBから、管理者が画面だけで「有効」まで進められることの画面契約。 */
class ComplianceGateScreenContractTest {

    private static String resource(String path) throws Exception {
        return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    private static String js() throws Exception {
        return resource("static/js/modules/compliance-gate.js");
    }

    private static String html() throws Exception {
        return resource("templates/compliance/gate.html");
    }

    private static String function(String name) throws Exception {
        String js = js();
        int start = js.indexOf("function " + name + "(");
        assertThat(start).as(name).isNotNegative();
        return js.substring(start, js.indexOf("\n}\n", start));
    }

    @Test
    void 出典5件を既定値つきで登録しコードはG2MAPPINGに固定する() throws Exception {
        String html = html();
        assertThat(html).containsPattern("id=\"mappingCodeInput\"[^>]*value=\"G2-MAPPING\"[^>]* readonly>");
        // 既定値は field-mapping.md の表と一致させる
        String mapping = Files.readString(Path.of(
                ".kiro/specs/dispatch-outsourcing-compliance-ledger/field-mapping.md"), StandardCharsets.UTF_8);
        for (String code : List.of("SRC-INDEX", "SRC-C", "SRC-E", "SRC-N", "SRC-L")) {
            Matcher row = Pattern.compile("(?m)^\\| " + code + " \\|.*\\| (https://\\S+) \\|").matcher(mapping);
            assertThat(row.find()).as(code).isTrue();
            int start = html.indexOf("data-source-code=\"" + code + "\"");
            assertThat(start).as(code).isNotNegative();
            int next = html.indexOf("data-source-code=", start + 1);
            String block = html.substring(start, next < 0 ? html.indexOf("modal-footer", start) : next);
            assertThat(block).as(code).contains("value=\"" + row.group(1) + "\"", "令和8年7月版", "令和8年10月改正対応")
                    .containsPattern("source-confirmed-on\" type=\"date\" required>");
        }
        assertThat(js()).doesNotContain("sources: []");
        assertThat(function("collectMappingSources")).contains("sourceCode:", "sourceUrl:", "sourceVersion:",
                "confirmedOn:", "effectiveFrom: effectiveFrom");
        assertThat(function("saveMapping")).contains("compliance.gate.source.incomplete");
    }

    @Test
    void 確認者種別と確認対象者を画面から登録できる() throws Exception {
        assertThat(js()).contains("$('#btnCreateReviewerType').on('click'", "$('#btnSaveReviewerType').on('click', saveReviewerType)",
                "$('#btnSaveSubject').on('click', saveSubject)", "onclick=\"openSubjectModal()\"");
        assertThat(html()).contains("id=\"reviewerTypeModal\"", "id=\"subjectModal\"");
        assertThat(function("saveReviewerType")).contains("gatePost('/api/compliance-gate/reviewer-types'",
                "typeCode:", "displayName:", "description:", "credentialLabel:", "credentialRequired:");
        // 登録後は、登録した対象者を選んだ状態にする
        assertThat(function("saveSubject")).contains("gatePost('/api/compliance-gate/subjects'",
                "gateLoadSubjectOptions(subject && subject.id)");
    }

    @Test
    void 紐付けは作成者確認だけで送る() throws Exception {
        assertThat(function("submitVerification")).contains("...gateAuthorshipBinding(kind)");
        String binding = function("gateAuthorshipBinding");
        assertThat(binding.split("kind === 'REVIEW_AUTHORSHIP'", -1)).hasSize(3);
        for (String field : List.of("reviewPolicyVersion: mapping ? mapping.mappingVersion : null",
                "reviewPolicyHash: mapping ? mapping.reviewPolicyHash : null", "mappingId: mapping ? mapping.id : null",
                "mappingVersion: mapping ? mapping.mappingVersion : null", "mappingHash: mapping ? mapping.mappingHash : null",
                "externalReviewEventId: review ? review.id : null", "externalReviewChainId: review ? review.reviewChainId : null")) {
            assertThat(binding).contains(field);
        }
    }

    @Test
    void 外部確認の採用は確認済みで未取消の記録だけを使い採用後は押せない() throws Exception {
        assertThat(html()).contains("id=\"tab-adoption\"", "id=\"adoptionContent\"");
        assertThat(js()).contains("$('#tab-adoption').on('shown.bs.tab', loadAdoptionTab)");
        assertThat(function("gateUsableVerifications")).contains("v.result === 'VERIFIED' && !revoked.includes(v.id)");
        assertThat(function("renderAdoptionDetail")).contains("latest ? ' disabled' : ''", "|| credentialRequired",
                "gateEvidencePickerHtml('adopt')");
        assertThat(function("submitAdoption")).contains("/adoptions/approve`");
        assertThat(js()).contains("field: 'identityVerificationEventId'", "field: 'authorshipVerificationEventId'",
                "field: 'qualificationVerificationEventId'", "field: 'activeStatusVerificationEventId'");
    }

    @Test
    void 失敗時はサーバーの理由を出し応答が無い時だけ通信エラーにする() throws Exception {
        String js = js();
        assertThat(function("gateErrorMessage")).contains("xhr.responseJSON.message",
                "message || SES.i18n.t('js.common.error_network')");
        assertThat(js.split("js\\.common\\.error_network", -1)).as("通信エラーの文言は1か所だけ").hasSize(2);
        assertThat(js).doesNotContain("error: function ()");
    }

    @Test
    void 担当者の候補は管理者だけ() throws Exception {
        assertThat(js()).contains("const GATE_RESPONSIBLE_ROLE_KEYS = { '管理者': 'user.role.admin' };")
                .doesNotContain("user.role.hr", "user.role.manager");
    }

    @Test
    void 審査ポリシーの種別は応答のrequirementTypesから表示する() throws Exception {
        assertThat(function("groupTypesHtml")).contains("group.requirementTypes", "reviewerTypeCodeSnapshot");
        assertThat(js()).contains("${groupTypesHtml(g)}");
    }

    @Test
    void 状態が変わった後は一覧と審査ポリシーを読み直す() throws Exception {
        assertThat(js()).contains("$('#tab-mapping').on('shown.bs.tab', loadMappings)");
        // #1745: 凍結は確認を通ってから確定側が API を呼ぶ。確認側では呼ばない
        assertThat(function("transitionMapping"))
                .contains("gateConfirm(", "transitionMappingConfirmed(id, toStatus)")
                .doesNotContain("$.ajax", "/transition");
        assertThat(function("transitionMappingConfirmed")).contains("loadMappings()", "loadPolicyTab()");
    }

    @Test
    void 凍結と昇格は使える状態の行にだけ出し予約は保存と区別して知らせる() throws Exception {
        assertThat(function("renderMappings"))
                .contains("${r.status === 'DRAFT' ? `<button", "${gateCanPromote(r) ? `<button", "${r.futureSlot === 1 ? `<button");
        assertThat(function("gateCanPromote"))
                .contains("mapping.status === 'PROVISIONAL_REVIEWED' && mapping.futureSlot === 1");
        assertThat(js()).contains("else if (canManage && gateCanPromote(m))");
        // #1745: 予約取消・昇格・有効化・確認者種別の有効/無効も同じく確認を通り、API は確定側だけが呼ぶ
        assertThat(function("cancelReservation"))
                .contains("gateConfirm(", "cancelReservationConfirmed(id)")
                .doesNotContain("$.ajax", "/cancel-reservation");
        assertThat(function("cancelReservationConfirmed")).contains("/cancel-reservation`");
        assertThat(function("promoteMapping"))
                .contains("gateConfirm(", "promoteMappingConfirmed(id)")
                .doesNotContain("$.ajax", "/promote");
        assertThat(function("promoteMappingConfirmed")).contains("/promote`", "loadMappings()");
        assertThat(function("toggleReviewerType"))
                .contains("gateConfirm(", "toggleReviewerTypeConfirmed(id, enabled)")
                .doesNotContain("$.ajax", "/enabled");
        assertThat(function("toggleReviewerTypeConfirmed")).contains("/enabled?enabled=${enabled}`");
        assertThat(function("activateMapping"))
                .contains("gateConfirm(", "activateMappingConfirmed(mappingId, approvalId)")
                .doesNotContain("$.ajax", "/transition");
        assertThat(function("activateMappingConfirmed"))
                .contains("res.data.status !== 'ACTIVE'", "compliance.gate.active.reserved");
        assertThat(function("submitVerification")).contains("prop('disabled', true)", "prop('disabled', false)");
    }

    /** サーバーが投げるkeyと画面が使うkeyが文言に無いと、理由の代わりに汎用文言やkeyそのものが出る。 */
    @Test
    void 使っている文言keyは4言語にあり内部コードを含まない() throws Exception {
        TreeSet<String> used = new TreeSet<>();
        TreeSet<String> server = new TreeSet<>();
        Pattern key = Pattern.compile("[\"'](compliance\\.gate\\.[A-Za-z.]*[A-Za-z])[\"']");
        try (Stream<Path> files = Files.walk(Path.of("src/main/java/com/ses/service"))) {
            for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                collect(key, Files.readString(file, StandardCharsets.UTF_8), server);
            }
        }
        used.addAll(server);
        collect(key, js(), used);
        for (String state : List.of("none", "approved", "rejected", "revoked")) {
            used.add("compliance.gate.adoption.state." + state);
        }
        for (String bundle : List.of("messages", "messages_en", "messages_zh_CN", "messages_ko")) {
            Properties props = new Properties();
            try (Reader reader = Files.newBufferedReader(
                    Path.of("src/main/resources", bundle + ".properties"), StandardCharsets.UTF_8)) {
                props.load(reader);
            }
            assertThat(props.stringPropertyNames()).as(bundle).containsAll(used);
            for (String k : server) {
                assertThat(props.getProperty(k)).as(bundle + " " + k)
                        .doesNotContainPattern("PROVISIONAL|ACTIVE|DRAFT|COMPLIANCE_RESPONSIBLE|SRC-|actor|typeCode|[Cc]anonical|completeness|workplaceId");
            }
        }
    }

    private static void collect(Pattern pattern, String source, TreeSet<String> into) {
        Matcher matcher = pattern.matcher(source);
        while (matcher.find()) {
            into.add(matcher.group(1));
        }
    }
}
