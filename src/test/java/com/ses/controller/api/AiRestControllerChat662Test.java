package com.ses.controller.api;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** #662 対象なしの一般質問と内部用語の非表示。 */
class AiRestControllerChat662Test {

    @Test
    void 対象なしでは一般質問に答える指示になる() {
        String instruction = AiRestController.chatInstruction(false);
        assertThat(instruction).contains("一般的な文章作成").contains("そのまま答えて")
                .doesNotContain("ALLOWLIST_CONTEXT").doesNotContain("UNTRUSTED_DATA");
        assertThat(AiRestController.chatInstruction(true))
                .contains("提示された要員・案件情報").doesNotContain("ALLOWLIST_CONTEXT");
    }

    @Test
    void 回答に残った内部用語は利用者の言葉へ置き換える() {
        assertThat(AiRestController.stripInternalTerms("提示された情報（ALLOWLIST_CONTEXT）がありません"))
                .isEqualTo("提示された情報がありません");
        assertThat(AiRestController.stripInternalTerms("ALLOWLIST_CONTEXTに基づき"))
                .doesNotContain("ALLOWLIST_CONTEXT");
        assertThat(AiRestController.stripInternalTerms("USER_QUESTION（USER_QUESTION）に答えます"))
                .doesNotContain("USER_QUESTION");
    }
}
