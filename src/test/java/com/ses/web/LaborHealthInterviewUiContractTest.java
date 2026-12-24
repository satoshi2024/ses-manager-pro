package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * PR #1283 レビュー中8: 労働条件のJSON直書き・英字コードのprompt・
 * 参加者と健康管理の番号手入力を、フォームと選択式に置き換えたことの確認。
 * 集団分析はファイル登録と閲覧者指定を画面からできること。
 */
class LaborHealthInterviewUiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative),
                StandardCharsets.UTF_8);
    }

    @Test
    void 労働条件はJSON直書きではなく全項目フォームと手当行で入力する() throws Exception {
        String js = read("static/js/modules/labor-condition.js");
        String html = read("templates/labor-condition/card.html");
        assertThat(js).doesNotContain("detailJson", "JSON.parse", "window.prompt");
        assertThat(html).doesNotContain("detailJson");
        // 前はJSONでしか入れられなかった項目がフォームにある。
        for (String field : List.of("probationFlag", "overtimeFlag", "deductionFlag",
                "salaryRaiseFlag", "bonusFlag", "retirementAllowanceFlag",
                "holidayPremiumRate", "dismissalGroundsDetail", "remarks")) {
            assertThat(js).as(field).contains("name: '" + field + "'");
        }
        assertThat(js).contains("lc-allowance-row", "addAllowance",
                "/api/autocomplete/legal-entities");
        assertThat(html).contains("lc-fields", "lc-allowances",
                "labor-condition-copy-modal", "lc-copy-reason");
    }

    @Test
    void 期限の判断と無期転換はpromptではなく選択モーダルで入力する() throws Exception {
        String js = read("static/js/modules/labor-contract-deadlines.js");
        String html = read("templates/labor-contract-deadlines/list.html");
        assertThat(js).doesNotContain("window.prompt", "toISOString");
        assertThat(html).contains("labor-deadline-modal", "ld-decision",
                "laborDeadline.decision.RENEW", "ld-applied-date");
    }

    @Test
    void 面談参加者は番号ではなく種別と氏名で選ぶ() throws Exception {
        String js = read("static/js/modules/interview.js");
        String html = read("templates/interview/list.html");
        assertThat(html).doesNotContain("USER:1", "CUSTOMER_CONTACT:3");
        assertThat(js).contains("/api/autocomplete/assignable-users",
                "/api/autocomplete/engineer-options",
                "/api/autocomplete/candidate-options",
                "/api/autocomplete/customer-contact-options",
                "iv-participant-type", "iv-participant-person");
    }

    @Test
    void 健康管理の対象者と事業場は選択式で集団分析は画面から登録できる() throws Exception {
        String js = read("static/js/modules/health.js");
        assertThat(js).doesNotContain("field('wkEngineerId'", "field('wkUserId'",
                "field('wkWorkplaceId'", "field('planWorkplaceId'",
                "field('rdWorkplaceId'");
        assertThat(js).contains("selectField('wkEngineerId'",
                "/api/autocomplete/engineer-options",
                "/api/autocomplete/assignable-users",
                "data-group-doc", "data-group-viewer", "gaFile",
                "/document", "/viewers", "improvementNote");
    }
}
