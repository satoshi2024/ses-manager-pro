package com.ses.service.ai.impl;

import com.ses.service.ai.copilot.summary.CopilotSummaryPromptTemplate;

/**
 * mock/rule 時および gemini+外部送信禁止時の決定的応答。
 */
public final class MockAiResponses {

    public static final String COPILOT_RESPONSE_VERSION = CopilotSummaryPromptTemplate.MOCK_RESPONSE_VERSION;
    public static final String MOCK_UNAVAILABLE_PREFIX = "【モック応答】現在、外部AI連携は無効";

    private MockAiResponses() {
    }

    public static boolean isMockUnavailableMessage(String text) {
        return text != null && text.startsWith(MOCK_UNAVAILABLE_PREFIX);
    }

    public static String generate(String prompt) {
        if (prompt != null && prompt.contains("[TASK:MANAGEMENT_COPILOT]")) {
            String claimKeysJson = extractCopilotClaimKeysJson(prompt);
            return """
                    {
                      "summaryText": "登録された指標キーを確認しました。数値は画面の指標カードを参照してください。",
                      "claimKeys": %s
                    }
                    """.formatted(claimKeysJson);
        }
        // #724 AI-02: 提案ドラフトの架空JSONは返さない。local provider では
        // ProposalDraftServiceImpl が 503 error.ai.mockUnavailable で止め、ここへ来ても
        // 下のモック案内文（JSONでない）になるため、架空の本文・スコアは保存され得ない。
        // 取込タスク（[TASK:INGEST]）では架空要員データを返さず空の構造化JSONを返す（#442）。
        if (prompt != null && prompt.contains("[TASK:INGEST]")) {
            return """
                    {
                      "engineer": {},
                      "skills": [],
                      "careers": [],
                      "warnings": ["外部AI連携が無効（モックモード）のため解析結果は空です。"]
                    }
                    """;
        }
        // 通常チャット等では架空要員の固定JSONを返さず、モックである旨を明示する（#442）。
        return MOCK_UNAVAILABLE_PREFIX + "（モックモード）のため、実際のAI回答は生成されません。"
                + "架空の要員・案件データは表示しません。AIプロバイダー設定（AI_PROVIDER）と"
                + "外部送信設定をご確認ください。";
    }

    private static String extractCopilotClaimKeysJson(String prompt) {
        for (String line : prompt.split("\n")) {
            if (line.startsWith("summary.claimKeys=")) {
                String keys = line.substring("summary.claimKeys=".length()).trim();
                if (!keys.isBlank()) {
                    String joined = java.util.Arrays.stream(keys.split(","))
                            .map(String::trim)
                            .filter(s -> !s.isBlank())
                            .map(s -> "\"" + s + "\"")
                            .collect(java.util.stream.Collectors.joining(","));
                    if (!joined.isBlank()) {
                        return "[" + joined + "]";
                    }
                }
            }
        }
        return "[\"kpi.utilization\"]";
    }
}
