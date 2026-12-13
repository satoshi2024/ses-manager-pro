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
        // 提案ドラフトはtask markerでのみ判定する。チャット本文に「提案メール」と
        // 書かれただけで架空のJSONドラフトを返さない（#442）。
        if (prompt != null && prompt.contains("[TASK:PROPOSAL_DRAFT]")) {
            return """
                    {
                      "emailText": "【モック応答】この度はお世話になります。株式会社SESの営業担当です。貴社の「Webシステム開発」案件につきまして、弊社の優秀なエンジニア（Y.T）をご提案させていただきます。",
                      "matchReason": "JavaおよびSpring BootでのAPI開発経験が豊富であり、貴社案件の要件に合致しています。",
                      "sellingPoints": "コミュニケーション能力が高く、チーム開発でのリーダー経験もあります。",
                      "matchScore": 85,
                      "reason": "必須スキルと単価が適合しています。",
                      "sellingPoints": "即戦力として期待できます。",
                      "score": 85
                    }
                    """;
        }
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
