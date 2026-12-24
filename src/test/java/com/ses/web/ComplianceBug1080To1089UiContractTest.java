package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 結合テスト R5 #1080〜#1089 の画面・文言側の回帰確認。
 * サーバ側の挙動は各 service / rule の単体試験で確認する。
 */
class ComplianceBug1080To1089UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 雇用条件未登録とBP派遣の指摘に表示名がある() throws Exception {
        // #1080 / #1081
        String js = read("static/js/modules/contract-compliance.js");
        assertThat(js).contains(
                "MISSING_WORKER_EMPLOYMENT: { key: 'compliance.finding.missingWorkerEmployment'",
                "BP_WORKER_DISPATCH: { key: 'compliance.finding.bpWorkerDispatch'",
                "compliance.finding.missingWorkerItem.");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "compliance.finding.bpWorkerDispatch=",
                    "compliance.finding.missingWorkerItem.EMPLOYMENT=");
        }
    }

    @Test
    void 派遣元事業所の所在地の文言が全言語にある() throws Exception {
        // #1082: 内部キーが台帳PDFに印字されていた。
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains("doc.dispatchOfficeAddress=");
        }
        assertThat(read("messages.properties"))
                .contains("doc.dispatchOfficeAddress=派遣元事業所の所在地");
    }

    @Test
    void イベント履歴は統一履歴を読み日時と表示名で出す() throws Exception {
        // #1085
        String js = read("static/js/modules/compliance-gate.js");
        assertThat(js).contains("/history`", "gateHistoryCategoryLabel",
                        "actorDisplayName", "replace('T', ' ').substring(0, 16)")
                .doesNotContain("history.subjectId", "r.reviewerSubjectId || ''");
    }

    @Test
    void 確認手法と照会元の説明と不足項目名が出る() throws Exception {
        // #1086
        String js = read("static/js/modules/compliance-gate.js");
        // 不足項目名は接頭辞＋項目名の連結で引く（項目の値域は ComposedMessageKeyCoverageTest の台帳）
        assertThat(js).contains("compliance.gate.verification.hint",
                "compliance.gate.verification.missingFields",
                "'compliance.gate.verification.field.' + field[1]",
                "'method', '確認手法コード'", "'source', '照会元コード'");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            assertThat(read(bundle)).as(bundle).contains(
                    "compliance.gate.verification.field.method=",
                    "compliance.gate.verification.field.source=");
        }
        String migration = Files.readString(Path.of(
                "src/main/resources/db/migration/V252__compliance_verification_master_seed.sql"),
                StandardCharsets.UTF_8);
        assertThat(migration).contains("DOCUMENT_CHECK", "OFFICIAL_REGISTRY_LOOKUP",
                "OFFICIAL_REGISTRY", "PROFESSIONAL_ASSOCIATION");
    }

    @Test
    void 交付一覧に交付方法と希望確認が出る() throws Exception {
        // #1087
        String js = read("static/js/modules/contract-compliance.js");
        assertThat(js).contains("cpp.document.method.EMAIL", "recipientWishConfirmedDate");
        assertThat(read("templates/contract/detail.html")).contains("#{cpp.document.method}");
    }

    @Test
    void 帳票生成後はprofileの版だけを読み直す() throws Exception {
        // #1088
        String js = read("static/js/modules/contract-compliance.js");
        assertThat(js).contains("function refreshProfileVersion()",
                "loadDocuments();\n                    refreshProfileVersion();");
    }
}
