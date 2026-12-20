package com.ses.service.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #724 AI-07 共通parser: 前後の説明文・コードブロック、必須key欠落、型違い、長さ超過。
 */
class AiResponseJsonParserTest {

    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void コードブロックと前後の説明文を取り除いて解析する() {
        String matching = """
                こちらが結果です。
                ```json
                {"reason":"必須スキルが合います","sellingPoints":"即戦力です","score":80}
                ```
                以上です。""";
        JsonNode root = AiResponseJsonParser.parse(mapper, matching, AiGatewayRequest.USE_MATCHING);
        assertEquals("必須スキルが合います", root.get("reason").asText());
        assertEquals(80, root.get("score").asInt());

        // コードブロックなし・前後説明文だけの場合も同じ。
        String proposal = "結果: {\"emailText\":\"本文\",\"matchReason\":\"理由\","
                + "\"sellingPoints\":\"強み\"} ご確認ください";
        JsonNode draft = AiResponseJsonParser.parse(mapper, proposal, AiGatewayRequest.USE_PROPOSAL_DRAFT);
        assertEquals("本文", draft.get("emailText").asText());

        // 説明文中の括弧をJSON本体と誤らない。
        JsonNode withBracketProse = AiResponseJsonParser.parse(mapper,
                "結果[1]はこちら: {\"reason\":\"理由\",\"sellingPoints\":\"強み\"}",
                AiGatewayRequest.USE_MATCHING);
        assertEquals("理由", withBracketProse.get("reason").asText());

        // normalizeは後段DTO解析へ渡せるJSON文字列だけを返す。
        assertEquals("{\"engineer\":{},\"skills\":[],\"careers\":[],\"warnings\":[]}",
                AiResponseJsonParser.normalize(mapper,
                        "解析しました\n```\n{\"engineer\":{},\"skills\":[],\"careers\":[],\"warnings\":[]}\n```",
                        AiGatewayRequest.USE_INGEST_RESUME));
    }

    @Test
    void 文字列内の括弧やコードブロック記号で切り出さない() {
        String text = "{\"reason\":\"波括弧}と```を含みます\",\"sellingPoints\":\"強み\"}";
        JsonNode root = AiResponseJsonParser.parse(mapper, text, AiGatewayRequest.USE_MATCHING);
        assertEquals("波括弧}と```を含みます", root.get("reason").asText());
    }

    @Test
    void 必須key欠落と空文字は落とす() {
        assertInvalid("{\"sellingPoints\":\"強み\"}", AiGatewayRequest.USE_MATCHING);
        assertInvalid("{\"reason\":\"  \",\"sellingPoints\":\"強み\"}", AiGatewayRequest.USE_MATCHING);
        assertInvalid("{\"emailText\":\"本文\",\"matchReason\":\"理由\"}",
                AiGatewayRequest.USE_PROPOSAL_DRAFT);
        assertInvalid("{\"skills\":[]}", AiGatewayRequest.USE_INGEST_RESUME);
        assertInvalid("{\"warnings\":[]}", AiGatewayRequest.USE_INGEST_PROJECT);
        assertInvalid("{\"warnings\":[]}", AiGatewayRequest.USE_INGEST_BP);
        assertInvalid("{\"summaryText\":\"要約\"}", AiGatewayRequest.USE_COPILOT);
        assertInvalid("{}", AiGatewayRequest.USE_LEARNING_CANDIDATE);
    }

    @Test
    void 型違いは落とす() {
        assertInvalid("{\"reason\":123,\"sellingPoints\":\"強み\"}", AiGatewayRequest.USE_MATCHING);
        assertInvalid("{\"engineer\":\"氏名\",\"skills\":[]}", AiGatewayRequest.USE_INGEST_RESUME);
        assertInvalid("{\"engineer\":{},\"skills\":{}}", AiGatewayRequest.USE_INGEST_RESUME);
        assertInvalid("{\"engineer\":{},\"warnings\":[123]}", AiGatewayRequest.USE_INGEST_RESUME);
        assertInvalid("{\"summaryText\":\"要約\",\"claimKeys\":\"kpi.utilization\"}",
                AiGatewayRequest.USE_COPILOT);
        assertInvalid("{\"courseIds\":[\"1\"]}", AiGatewayRequest.USE_LEARNING_CANDIDATE);
        // 用途schemaのある応答はrootがobjectでなければ落とす。
        assertInvalid("[{\"reason\":\"理由\"}]", AiGatewayRequest.USE_MATCHING);
    }

    @Test
    void 長さ超過は落とす() {
        String longReason = "あ".repeat(10_001);
        assertInvalid("{\"reason\":\"" + longReason + "\",\"sellingPoints\":\"強み\"}",
                AiGatewayRequest.USE_MATCHING);
        String manyWarnings = "[" + "\"警告\",".repeat(100) + "\"警告\"]";
        assertInvalid("{\"engineer\":{},\"warnings\":" + manyWarnings + "}",
                AiGatewayRequest.USE_INGEST_RESUME);
    }

    @Test
    void 任意keyと未知keyは許容しスコアの範囲は検査しない() {
        // score/matchScoreは任意（AI-02・AI-04でサーバー規則計算が正本になるため）。
        JsonNode matching = AiResponseJsonParser.parse(mapper,
                "{\"reason\":\"理由\",\"sellingPoints\":\"強み\",\"score\":999,\"extra\":true}",
                AiGatewayRequest.USE_MATCHING);
        assertEquals(999, matching.get("score").asInt());
        // score/matchScoreは消費しないため型も検査しない（文字列でも理由・本文は採用する。AI-04）。
        AiResponseJsonParser.parse(mapper,
                "{\"reason\":\"理由\",\"sellingPoints\":\"強み\",\"score\":\"999\"}",
                AiGatewayRequest.USE_MATCHING);
        AiResponseJsonParser.parse(mapper,
                "{\"emailText\":\"本文\",\"matchReason\":\"理由\",\"sellingPoints\":\"強み\","
                        + "\"matchScore\":\"85\"}", AiGatewayRequest.USE_PROPOSAL_DRAFT);
        JsonNode draft = AiResponseJsonParser.parse(mapper,
                "{\"emailText\":\"本文\",\"matchReason\":\"理由\",\"sellingPoints\":\"強み\"}",
                AiGatewayRequest.USE_PROPOSAL_DRAFT);
        assertTrue(draft.get("matchScore") == null);
        // 取込のwarnings省略は許容する（DTO側で補える）。
        AiResponseJsonParser.parse(mapper, "{\"project\":{}}", AiGatewayRequest.USE_INGEST_PROJECT);
        // 学習候補は配列・objectの両形。
        assertEquals(2, AiResponseJsonParser.parse(mapper, "[1,2]",
                AiGatewayRequest.USE_LEARNING_CANDIDATE).size());
        assertEquals(1, AiResponseJsonParser.parse(mapper, "候補: {\"courseIds\":[3]}",
                AiGatewayRequest.USE_LEARNING_CANDIDATE).get("courseIds").size());
    }

    @Test
    void jsonでない応答と空応答は本文を含まない固定文言で落とす() {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AiResponseJsonParser.parse(mapper, "秘密の本文です", AiGatewayRequest.USE_MATCHING));
        assertEquals(AiResponseJsonParser.INVALID_MESSAGE, ex.getMessage());
        assertInvalid("", AiGatewayRequest.USE_MATCHING);
        assertInvalid(null, AiGatewayRequest.USE_MATCHING);
        assertInvalid("{\"reason\":", AiGatewayRequest.USE_MATCHING);
        assertInvalid("null", AiGatewayRequest.USE_MATCHING);
    }

    private void assertInvalid(String text, String useCase) {
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> AiResponseJsonParser.parse(mapper, text, useCase), useCase + ": " + text);
        assertEquals(AiResponseJsonParser.INVALID_MESSAGE, ex.getMessage());
    }
}
