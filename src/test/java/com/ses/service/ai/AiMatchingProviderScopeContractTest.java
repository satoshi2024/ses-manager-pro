package com.ses.service.ai;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/** 規則部分（RuleMatchingEngine）が認可実装とBP法人predicateを持つ契約テスト（#724 AI-05）。 */
class AiMatchingProviderScopeContractTest {
    @Test
    void 規則エンジンは共通scopeGuardとBP法人predicateを使用する() throws Exception {
        String rule = source("com/ses/service/ai/impl/RuleMatchingEngine.java");
        String gemini = source("com/ses/service/ai/impl/GeminiMatchingServiceImpl.java");
        // 候補検索・採点は規則エンジン1か所だけ。Gemini側はAI説明の重ね掛けだけを持つ。
        assertTrue(rule.contains("AiMatchingScopeGuard"));
        assertTrue(rule.contains("BpAvailability::getLegalEntityId"));
        assertTrue(rule.contains("matchingScopeGuard.allowsBp"));
        assertTrue(gemini.contains("RuleMatchingEngine"));
        assertTrue(gemini.contains("AiGatewayRequest.legacyMatching(context)"));
        // #816 送信（submit）と回収（collect）に分かれた。AI説明は規則候補だけに重ねる。
        assertTrue(gemini.contains("submitExplanation(candidate, context, deadline)"));
        assertTrue(gemini.contains("collectExplanation(dto"));
    }

    private static String source(String relative) throws Exception {
        return Files.readString(Path.of("src/main/java").resolve(relative), StandardCharsets.UTF_8);
    }
}
