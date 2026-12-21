package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.config.AiConfig;
import com.ses.service.ai.AiGenerationResult;
import com.ses.service.ai.AiProviderFailureException;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #724 AI-06 provider応答のtoken usage取得と用途別出力上限のrequest反映。
 * Geminiは {@code usageMetadata}、OpenAI互換は {@code usage} を読む。
 */
class AiProviderUsageParseTest {

    @Test
    @SuppressWarnings("unchecked")
    void geminiはusageMetadataを返し出力上限を付ける() {
        AiConfig config = new AiConfig();
        config.setProvider("gemini");
        config.setApiKey("test-key");
        config.setModel("some-model");
        RestTemplate rest = mock(RestTemplate.class);
        ArgumentCaptor<HttpEntity<Map<String, Object>>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        when(rest.postForEntity(anyString(), entity.capture(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]}}],"
                        + "\"usageMetadata\":{\"promptTokenCount\":120,\"candidatesTokenCount\":30,"
                        + "\"thoughtsTokenCount\":10,\"totalTokenCount\":160}}"));
        var svc = new GeminiTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class), null);

        AiGenerationResult result = svc.generateWithUsage("prompt", 512);

        assertThat(result.text()).isEqualTo("ok");
        assertThat(result.usage().promptTokenCount()).isEqualTo(120);
        assertThat(result.usage().candidateTokenCount()).isEqualTo(30);
        assertThat(result.usage().thoughtsTokenCount()).isEqualTo(10);
        assertThat(result.usage().totalTokenCount()).isEqualTo(160);
        Map<String, Object> generationConfig =
                (Map<String, Object>) entity.getValue().getBody().get("generationConfig");
        assertThat(generationConfig).containsEntry("maxOutputTokens", 512);
    }

    @Test
    void geminiはusage欠落時に計測なしを返す() {
        AiConfig config = new AiConfig();
        config.setProvider("gemini");
        config.setApiKey("test-key");
        config.setModel("some-model");
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]}}]}"));
        var svc = new GeminiTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class), null);
        assertThat(svc.generateWithUsage("prompt", 512).usage()).isNull();
    }

    @Test
    @SuppressWarnings("unchecked")
    void openAi互換はusageを返し出力上限を付ける() {
        AiConfig config = new AiConfig();
        config.setProvider("openai-compatible");
        config.setApiKey("test-key");
        config.setApiUrl("https://ai.example.com/v1/chat/completions");
        config.setAllowedHost("ai.example.com");
        config.setModel("some-model");
        RestTemplate rest = mock(RestTemplate.class);
        ArgumentCaptor<HttpEntity<Map<String, Object>>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        when(rest.postForEntity(anyString(), entity.capture(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"choices\":[{\"message\":{\"content\":\"ok\"}}],"
                        + "\"usage\":{\"prompt_tokens\":200,\"completion_tokens\":40,\"total_tokens\":240,"
                        + "\"completion_tokens_details\":{\"reasoning_tokens\":5}}}"));
        var svc = new OpenAiCompatibleTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class));

        AiGenerationResult result = svc.generateWithUsage("prompt", 1024);

        assertThat(result.text()).isEqualTo("ok");
        assertThat(result.usage().promptTokenCount()).isEqualTo(200);
        assertThat(result.usage().candidateTokenCount()).isEqualTo(40);
        assertThat(result.usage().thoughtsTokenCount()).isEqualTo(5);
        assertThat(result.usage().totalTokenCount()).isEqualTo(240);
        assertThat(entity.getValue().getBody()).containsEntry("max_tokens", 1024);
    }

    @Test
    @SuppressWarnings("unchecked")
    void deepseekではthinkingを無効化しcacheHitTokenを読む() {
        // #815/#818/#821
        AiConfig config = new AiConfig();
        config.setProvider("openai-compatible");
        config.setApiKey("test-key");
        config.setApiUrl("https://api.deepseek.com/chat/completions");
        config.setAllowedHost("api.deepseek.com");
        config.setModel("deepseek-v4-flash");
        RestTemplate rest = mock(RestTemplate.class);
        ArgumentCaptor<HttpEntity<Map<String, Object>>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        when(rest.postForEntity(anyString(), entity.capture(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"choices\":[{\"finish_reason\":\"stop\","
                        + "\"message\":{\"content\":\"{}\"}}],"
                        + "\"usage\":{\"prompt_tokens\":239,\"completion_tokens\":40,"
                        + "\"total_tokens\":279,\"prompt_cache_hit_tokens\":200,"
                        + "\"prompt_cache_miss_tokens\":39}}"));
        var svc = new OpenAiCompatibleTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class));

        AiGenerationResult result = svc.generateWithUsage("prompt", 1024, true);

        assertThat(entity.getValue().getBody())
                .containsEntry("thinking", Map.of("type", "disabled"));
        assertThat(result.usage().cachedContentTokenCount()).isEqualTo(200);
    }

    @Test
    @SuppressWarnings("unchecked")
    void deepseek以外へthinking指定を送らない() {
        AiConfig config = new AiConfig();
        config.setProvider("openai-compatible");
        config.setApiKey("test-key");
        config.setApiUrl("https://ai.example.com/v1/chat/completions");
        config.setAllowedHost("ai.example.com");
        config.setModel("some-model");
        RestTemplate rest = mock(RestTemplate.class);
        ArgumentCaptor<HttpEntity<Map<String, Object>>> entity = ArgumentCaptor.forClass(HttpEntity.class);
        when(rest.postForEntity(anyString(), entity.capture(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}"));
        var svc = new OpenAiCompatibleTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class));

        svc.generateWithUsage("prompt", 1024);

        assertThat(entity.getValue().getBody()).doesNotContainKey("thinking");
    }

    @Test
    void 出力上限で切れた応答は成功にしない() {
        // #815 finish_reason=length（thinkingが出力上限を食った場合等）
        AiConfig config = new AiConfig();
        config.setProvider("openai-compatible");
        config.setApiKey("test-key");
        config.setApiUrl("https://api.deepseek.com/chat/completions");
        config.setAllowedHost("api.deepseek.com");
        config.setModel("deepseek-v4-flash");
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"choices\":[{\"finish_reason\":\"length\","
                        + "\"message\":{\"content\":\"{\\\"proposalText\\\":\\\"途中\"}}],"
                        + "\"usage\":{\"prompt_tokens\":405,\"completion_tokens\":1024,"
                        + "\"total_tokens\":1429}}"));
        var svc = new OpenAiCompatibleTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class));

        // #833 解析失敗でもusageを例外に載せ、監査RESULTへtokenを残せるようにする。
        assertThatThrownBy(() -> svc.generateWithUsage("prompt", 1024, true))
                .isInstanceOf(AiProviderFailureException.class)
                .satisfies(ex -> {
                    AiProviderFailureException failure = (AiProviderFailureException) ex;
                    assertThat(failure.getCode()).isEqualTo(500);
                    assertThat(failure.getMessageKey()).isEqualTo("error.ai.parseError");
                    assertThat(failure.usage()).isNotNull();
                    assertThat(failure.usage().promptTokenCount()).isEqualTo(405);
                    assertThat(failure.usage().candidateTokenCount()).isEqualTo(1024);
                    assertThat(failure.usage().totalTokenCount()).isEqualTo(1429);
                });
    }

    @Test
    void 本文が取れない応答でもusageを例外に載せる() {
        // #833 choices空・本文なし・本文が文字列でない場合も同型。
        for (String body : java.util.List.of(
                "{\"choices\":[],\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12}}",
                "{\"choices\":[{\"finish_reason\":\"stop\",\"message\":{}}],"
                        + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12}}",
                "{\"choices\":[{\"finish_reason\":\"content_filter\",\"message\":{\"content\":123}}],"
                        + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":2,\"total_tokens\":12}}")) {
            AiConfig config = new AiConfig();
            config.setProvider("openai-compatible");
            config.setApiKey("test-key");
            config.setApiUrl("https://ai.example.com/v1/chat/completions");
            config.setAllowedHost("ai.example.com");
            config.setModel("some-model");
            RestTemplate rest = mock(RestTemplate.class);
            when(rest.postForEntity(anyString(), any(), eq(String.class)))
                    .thenReturn(ResponseEntity.ok(body));
            var svc = new OpenAiCompatibleTextServiceImpl(config, rest, new ObjectMapper(),
                    mock(OutboundUrlGuard.class));
            assertThatThrownBy(() -> svc.generateWithUsage("prompt", 1024, true))
                    .isInstanceOf(AiProviderFailureException.class)
                    .satisfies(ex -> assertThat(((AiProviderFailureException) ex).usage()
                            .totalTokenCount()).isEqualTo(12));
        }
    }

    @Test
    void geminiは候補が無い応答を解析失敗にしusageと状態コードを例外に載せる() {
        // 空candidates・parts空・text空は空文字の成功にしない（OpenAI互換と統一）。
        // #833 解析失敗でもusageは例外に載せ、gatewayの失敗監査にtokenが残る。
        for (String body : java.util.List.of(
                "{\"candidates\":[],\"usageMetadata\":{\"promptTokenCount\":90,"
                        + "\"candidatesTokenCount\":0,\"totalTokenCount\":90}}",
                "{\"candidates\":[{\"content\":{\"parts\":[]}}],"
                        + "\"usageMetadata\":{\"promptTokenCount\":90,\"totalTokenCount\":90}}",
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"\"}]}}],"
                        + "\"usageMetadata\":{\"promptTokenCount\":90,\"totalTokenCount\":90}}")) {
            AiConfig config = new AiConfig();
            config.setProvider("gemini");
            config.setApiKey("test-key");
            config.setModel("some-model");
            RestTemplate rest = mock(RestTemplate.class);
            when(rest.postForEntity(anyString(), any(), eq(String.class)))
                    .thenReturn(ResponseEntity.ok(body));
            var svc = new GeminiTextServiceImpl(config, rest, new ObjectMapper(),
                    mock(OutboundUrlGuard.class), null);
            assertThatThrownBy(() -> svc.generateWithUsage("prompt", 512))
                    .isInstanceOf(AiProviderFailureException.class)
                    .satisfies(ex -> {
                        AiProviderFailureException failure = (AiProviderFailureException) ex;
                        assertThat(failure.getMessageKey()).isEqualTo("error.ai.parseError");
                        assertThat(failure.providerHttpStatus()).isEqualTo(200);
                        assertThat(failure.usage().totalTokenCount()).isEqualTo(90);
                    });
        }
    }

    @Test
    void テキスト用途で出力上限に当たっても本文を返す() {
        // #815レビュー指摘: チャット（requireJson=false）は切れた本文を表示できる。
        AiConfig config = new AiConfig();
        config.setProvider("openai-compatible");
        config.setApiKey("test-key");
        config.setApiUrl("https://api.deepseek.com/chat/completions");
        config.setAllowedHost("api.deepseek.com");
        config.setModel("deepseek-v4-flash");
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"choices\":[{\"finish_reason\":\"length\","
                        + "\"message\":{\"content\":\"長い回答の途中まで\"}}]}"));
        var svc = new OpenAiCompatibleTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class));

        assertThat(svc.generateWithUsage("prompt", 1024, false).text())
                .isEqualTo("長い回答の途中まで");
    }

    @Test
    void HTTPエラー応答と非JSON応答は状態コードを例外に載せる() {
        // #878 usageが読めなくても「応答を受け取った」ことを監査へ運ぶ。
        for (int status : java.util.List.of(401, 429)) {
            AiConfig config = openAiConfig();
            RestTemplate rest = mock(RestTemplate.class);
            when(rest.postForEntity(anyString(), any(), eq(String.class))).thenThrow(
                    org.springframework.web.client.HttpClientErrorException.create(
                            org.springframework.http.HttpStatus.valueOf(status), "err",
                            org.springframework.http.HttpHeaders.EMPTY, new byte[0],
                            java.nio.charset.StandardCharsets.UTF_8));
            var svc = new OpenAiCompatibleTextServiceImpl(config, rest, new ObjectMapper(),
                    mock(OutboundUrlGuard.class));
            assertThatThrownBy(() -> svc.generateWithUsage("prompt", 512))
                    .isInstanceOf(AiProviderFailureException.class)
                    .satisfies(ex -> {
                        AiProviderFailureException failure = (AiProviderFailureException) ex;
                        assertThat(failure.providerHttpStatus()).isEqualTo(status);
                        assertThat(failure.usage()).isNull();
                    });
        }
        // 5xx（OpenAI互換・Gemini）と200だが本文がJSONでない応答（両provider）。
        AiConfig config = openAiConfig();
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class))).thenThrow(
                org.springframework.web.client.HttpServerErrorException.create(
                        org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "err",
                        org.springframework.http.HttpHeaders.EMPTY, new byte[0],
                        java.nio.charset.StandardCharsets.UTF_8));
        var openAi = new OpenAiCompatibleTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class));
        assertThatThrownBy(() -> openAi.generateWithUsage("prompt", 512))
                .isInstanceOf(AiProviderFailureException.class)
                .satisfies(ex -> assertThat(((AiProviderFailureException) ex).providerHttpStatus())
                        .isEqualTo(503));

        RestTemplate nonJsonRest = mock(RestTemplate.class);
        when(nonJsonRest.postForEntity(anyString(), any(), eq(String.class)))
                .thenReturn(ResponseEntity.ok("not-json"));
        var openAiNonJson = new OpenAiCompatibleTextServiceImpl(openAiConfig(), nonJsonRest,
                new ObjectMapper(), mock(OutboundUrlGuard.class));
        assertThatThrownBy(() -> openAiNonJson.generateWithUsage("prompt", 512))
                .isInstanceOf(AiProviderFailureException.class)
                .satisfies(ex -> {
                    AiProviderFailureException failure = (AiProviderFailureException) ex;
                    assertThat(failure.getMessageKey()).isEqualTo("error.ai.parseError");
                    assertThat(failure.providerHttpStatus()).isEqualTo(200);
                    assertThat(failure.usage()).isNull();
                });

        AiConfig geminiConfig = new AiConfig();
        geminiConfig.setProvider("gemini");
        geminiConfig.setApiKey("test-key");
        geminiConfig.setModel("some-model");
        RestTemplate geminiRest = mock(RestTemplate.class);
        when(geminiRest.postForEntity(anyString(), any(), eq(String.class))).thenThrow(
                org.springframework.web.client.HttpServerErrorException.create(
                        org.springframework.http.HttpStatus.INTERNAL_SERVER_ERROR, "err",
                        org.springframework.http.HttpHeaders.EMPTY, new byte[0],
                        java.nio.charset.StandardCharsets.UTF_8));
        var gemini = new GeminiTextServiceImpl(geminiConfig, geminiRest, new ObjectMapper(),
                mock(OutboundUrlGuard.class), null);
        assertThatThrownBy(() -> gemini.generateWithUsage("prompt", 512))
                .isInstanceOf(AiProviderFailureException.class)
                .satisfies(ex -> assertThat(((AiProviderFailureException) ex).providerHttpStatus())
                        .isEqualTo(500));

        RestTemplate geminiNonJsonRest = mock(RestTemplate.class);
        when(geminiNonJsonRest.postForEntity(anyString(), any(), eq(String.class)))
                .thenReturn(ResponseEntity.ok("not-json"));
        var geminiNonJson = new GeminiTextServiceImpl(geminiConfig, geminiNonJsonRest,
                new ObjectMapper(), mock(OutboundUrlGuard.class), null);
        assertThatThrownBy(() -> geminiNonJson.generateWithUsage("prompt", 512))
                .isInstanceOf(AiProviderFailureException.class)
                .satisfies(ex -> {
                    AiProviderFailureException failure = (AiProviderFailureException) ex;
                    assertThat(failure.getMessageKey()).isEqualTo("error.ai.parseError");
                    assertThat(failure.providerHttpStatus()).isEqualTo(200);
                });
    }

    @Test
    void リダイレクト応答は本文がJSONでもHTMLでも成功や解析失敗にしない() {
        // 3xxはリダイレクト非追跡のため本文だけが返る。302+JSONを成功にせず、
        // 302+HTMLをPARSE_FAILED（解析失敗）に誤区分せず、状態コード付きで失敗にする。
        for (String body : java.util.List.of(
                "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"ok\"}]}}]}",
                "<html>redirect</html>")) {
            AiConfig geminiConfig = new AiConfig();
            geminiConfig.setProvider("gemini");
            geminiConfig.setApiKey("test-key");
            geminiConfig.setModel("some-model");
            RestTemplate geminiRest = mock(RestTemplate.class);
            when(geminiRest.postForEntity(anyString(), any(), eq(String.class))).thenReturn(
                    ResponseEntity.status(302).body(body));
            var gemini = new GeminiTextServiceImpl(geminiConfig, geminiRest, new ObjectMapper(),
                    mock(OutboundUrlGuard.class), null);
            assertThatThrownBy(() -> gemini.generateWithUsage("prompt", 512))
                    .isInstanceOf(AiProviderFailureException.class)
                    .satisfies(ex -> {
                        AiProviderFailureException failure = (AiProviderFailureException) ex;
                        assertThat(failure.getMessageKey()).isEqualTo("error.ai.unexpected");
                        assertThat(failure.providerHttpStatus()).isEqualTo(302);
                    });
        }
        for (String body : java.util.List.of(
                "{\"choices\":[{\"message\":{\"content\":\"ok\"}}]}",
                "<html>redirect</html>")) {
            RestTemplate rest = mock(RestTemplate.class);
            when(rest.postForEntity(anyString(), any(), eq(String.class))).thenReturn(
                    ResponseEntity.status(302).body(body));
            var openAi = new OpenAiCompatibleTextServiceImpl(openAiConfig(), rest,
                    new ObjectMapper(), mock(OutboundUrlGuard.class));
            assertThatThrownBy(() -> openAi.generateWithUsage("prompt", 512))
                    .isInstanceOf(AiProviderFailureException.class)
                    .satisfies(ex -> {
                        AiProviderFailureException failure = (AiProviderFailureException) ex;
                        assertThat(failure.getMessageKey()).isEqualTo("error.ai.unexpected");
                        assertThat(failure.providerHttpStatus()).isEqualTo(302);
                    });
        }
    }

    @Test
    void 解析失敗の状態コードは200固定でなく実状態コードを運ぶ() {
        // 2xxでも200以外（201等）ならその値を監査へ運ぶ（推定で埋めない）。
        AiConfig geminiConfig = new AiConfig();
        geminiConfig.setProvider("gemini");
        geminiConfig.setApiKey("test-key");
        geminiConfig.setModel("some-model");
        RestTemplate geminiRest = mock(RestTemplate.class);
        when(geminiRest.postForEntity(anyString(), any(), eq(String.class)))
                .thenReturn(ResponseEntity.status(201).body("not-json"));
        var gemini = new GeminiTextServiceImpl(geminiConfig, geminiRest, new ObjectMapper(),
                mock(OutboundUrlGuard.class), null);
        assertThatThrownBy(() -> gemini.generateWithUsage("prompt", 512))
                .isInstanceOf(AiProviderFailureException.class)
                .satisfies(ex -> assertThat(((AiProviderFailureException) ex).providerHttpStatus())
                        .isEqualTo(201));

        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class)))
                .thenReturn(ResponseEntity.status(201).body("not-json"));
        var openAi = new OpenAiCompatibleTextServiceImpl(openAiConfig(), rest,
                new ObjectMapper(), mock(OutboundUrlGuard.class));
        assertThatThrownBy(() -> openAi.generateWithUsage("prompt", 512))
                .isInstanceOf(AiProviderFailureException.class)
                .satisfies(ex -> assertThat(((AiProviderFailureException) ex).providerHttpStatus())
                        .isEqualTo(201));
    }

    @Test
    void 未知の状態コード応答も状態コードを例外に載せる() {
        // UnknownHttpStatusCodeException（499/520等の未知コード）は通信失敗ではなく
        // 応答受領として扱い、監査でMAY_HAVE_BEEN_SENTにしない。
        for (int status : java.util.List.of(499, 520)) {
            AiConfig geminiConfig = new AiConfig();
            geminiConfig.setProvider("gemini");
            geminiConfig.setApiKey("test-key");
            geminiConfig.setModel("some-model");
            RestTemplate geminiRest = mock(RestTemplate.class);
            when(geminiRest.postForEntity(anyString(), any(), eq(String.class))).thenThrow(
                    new org.springframework.web.client.UnknownHttpStatusCodeException(
                            status, "unknown", org.springframework.http.HttpHeaders.EMPTY,
                            new byte[0], java.nio.charset.StandardCharsets.UTF_8));
            var gemini = new GeminiTextServiceImpl(geminiConfig, geminiRest, new ObjectMapper(),
                    mock(OutboundUrlGuard.class), null);
            assertThatThrownBy(() -> gemini.generateWithUsage("prompt", 512))
                    .isInstanceOf(AiProviderFailureException.class)
                    .satisfies(ex -> assertThat(((AiProviderFailureException) ex).providerHttpStatus())
                            .isEqualTo(status));

            RestTemplate rest = mock(RestTemplate.class);
            when(rest.postForEntity(anyString(), any(), eq(String.class))).thenThrow(
                    new org.springframework.web.client.UnknownHttpStatusCodeException(
                            status, "unknown", org.springframework.http.HttpHeaders.EMPTY,
                            new byte[0], java.nio.charset.StandardCharsets.UTF_8));
            var openAi = new OpenAiCompatibleTextServiceImpl(openAiConfig(), rest,
                    new ObjectMapper(), mock(OutboundUrlGuard.class));
            assertThatThrownBy(() -> openAi.generateWithUsage("prompt", 512))
                    .isInstanceOf(AiProviderFailureException.class)
                    .satisfies(ex -> assertThat(((AiProviderFailureException) ex).providerHttpStatus())
                            .isEqualTo(status));
        }
    }

    @Test
    void geminiは複数partの本文を連結しthoughtを除く() {
        AiConfig config = new AiConfig();
        config.setProvider("gemini");
        config.setApiKey("test-key");
        config.setModel("some-model");
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"candidates\":[{\"content\":{\"parts\":["
                        + "{\"text\":\"考え中\",\"thought\":true},"
                        + "{\"text\":\"前半\"},{\"text\":\"後半\"}]}}]}"));
        var svc = new GeminiTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class), null);
        assertThat(svc.generateWithUsage("prompt", 512).text()).isEqualTo("前半後半");
    }

    @Test
    void geminiは出力上限で切れたJSONを成功にしない() {
        // OpenAI互換のfinish_reason=lengthと同型。テキスト用途は本文を返す。
        AiConfig config = new AiConfig();
        config.setProvider("gemini");
        config.setApiKey("test-key");
        config.setModel("some-model");
        String body = "{\"candidates\":[{\"finishReason\":\"MAX_TOKENS\","
                + "\"content\":{\"parts\":[{\"text\":\"{\\\"proposalText\\\":\\\"途中\"}]}}],"
                + "\"usageMetadata\":{\"promptTokenCount\":10,\"totalTokenCount\":20}}";
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(body));
        var svc = new GeminiTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class), null);
        assertThatThrownBy(() -> svc.generateWithUsage("prompt", 512, true))
                .isInstanceOf(AiProviderFailureException.class)
                .satisfies(ex -> {
                    AiProviderFailureException failure = (AiProviderFailureException) ex;
                    assertThat(failure.getMessageKey()).isEqualTo("error.ai.parseError");
                    assertThat(failure.providerHttpStatus()).isEqualTo(200);
                    assertThat(failure.usage().totalTokenCount()).isEqualTo(20);
                });
        assertThat(svc.generateWithUsage("prompt", 512, false).text())
                .isEqualTo("{\"proposalText\":\"途中");
    }

    @Test
    void openAi互換はcontent配列のtextpartを連結する() {
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class))).thenReturn(
                ResponseEntity.ok("{\"choices\":[{\"message\":{\"content\":["
                        + "{\"type\":\"text\",\"text\":\"前半\"},"
                        + "{\"type\":\"text\",\"text\":\"後半\"}]}}]}"));
        var svc = new OpenAiCompatibleTextServiceImpl(openAiConfig(), rest,
                new ObjectMapper(), mock(OutboundUrlGuard.class));
        assertThat(svc.generateWithUsage("prompt", 512).text()).isEqualTo("前半後半");
    }

    private static AiConfig openAiConfig() {
        AiConfig config = new AiConfig();
        config.setProvider("openai-compatible");
        config.setApiKey("test-key");
        config.setApiUrl("https://ai.example.com/v1/chat/completions");
        config.setAllowedHost("ai.example.com");
        config.setModel("some-model");
        return config;
    }

    @Test
    void 非同期取込の操作利用者が利用者上限判定に使われる() {
        // #819レビュー指摘: 認証が無いthreadではExecutionActorContextの操作利用者で数える。
        org.springframework.security.core.context.SecurityContextHolder.clearContext();
        assertThat(AiExecutionGatewayImpl.currentUserIdOrActor()).isNull();
        com.ses.common.audit.ExecutionActorContext.runAsOperator(42L,
                () -> assertThat(AiExecutionGatewayImpl.currentUserIdOrActor()).isEqualTo(42L));
        assertThat(AiExecutionGatewayImpl.currentUserIdOrActor()).isNull();
    }
}
