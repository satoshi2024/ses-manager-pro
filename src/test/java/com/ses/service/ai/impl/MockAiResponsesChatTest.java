package com.ses.service.ai.impl;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** モック応答が架空要員の固定JSONを通常結果に見せないこと（#442）。 */
class MockAiResponsesChatTest {

    @Test
    void 通常チャットにはモック案内を返し架空JSONを返さない() {
        String res = MockAiResponses.generate("Javaエンジニアのおすすめ案件を教えてください");
        assertThat(res).contains("モック").doesNotContain("山田 太郎", "\"engineer\"");
    }

    @Test
    void 提案メールという語だけではドラフトJSONを返さない() {
        String res = MockAiResponses.generate("提案メールを作成してください");
        assertThat(res).contains("モック").doesNotContain("emailText");
    }

    @Test
    void 提案ドラフトtaskではモック明示付きJSONを返す() {
        String res = MockAiResponses.generate("[TASK:PROPOSAL_DRAFT] draft");
        assertThat(res).contains("emailText", "【モック応答】");
    }
}
