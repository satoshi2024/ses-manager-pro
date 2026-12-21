package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.config.AiConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpEntity;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestTemplate;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #724 AI-07 requireJson時のprovider JSONモード
 * （Gemini: responseMimeType、OpenAI互換: response_format）。実APIは呼ばない。
 */
class AiJsonModeProviderTest {

    @Test
    @SuppressWarnings("unchecked")
    void geminiはrequireJsonでresponseMimeTypeを付ける() {
        AiConfig config = new AiConfig();
        config.setProvider("gemini");
        config.setApiKey("test-key");
        config.setModel("some-model");
        config.setApiUrl("https://generativelanguage.googleapis.com/v1beta/models");
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(
                        "{\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"{}\"}]}}]}"));
        GeminiTextServiceImpl svc = new GeminiTextServiceImpl(config, rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class), null);

        svc.generate("prompt", true);
        svc.generate("prompt");

        ArgumentCaptor<HttpEntity> captor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest, times(2)).postForEntity(anyString(), captor.capture(), eq(String.class));
        Map<String, Object> jsonBody = (Map<String, Object>) captor.getAllValues().get(0).getBody();
        Map<String, Object> generation = (Map<String, Object>) jsonBody.get("generationConfig");
        assertEquals("application/json", generation.get("responseMimeType"));
        Map<String, Object> plainBody = (Map<String, Object>) captor.getAllValues().get(1).getBody();
        Map<String, Object> plainGeneration = (Map<String, Object>) plainBody.get("generationConfig");
        assertFalse(plainGeneration.containsKey("responseMimeType"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void openAi互換はrequireJsonでresponseFormatを付ける() {
        AiConfig config = new AiConfig();
        config.setProvider("openai-compatible");
        config.setApiKey("test-key");
        config.setApiUrl("https://ai.example.com/v1/chat/completions");
        config.setAllowedHost("ai.example.com");
        config.setModel("some-model");
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class)))
                .thenReturn(ResponseEntity.ok(
                        "{\"choices\":[{\"message\":{\"content\":\"{}\"}}]}"));
        OpenAiCompatibleTextServiceImpl svc = new OpenAiCompatibleTextServiceImpl(config, rest,
                new ObjectMapper(), mock(OutboundUrlGuard.class));

        svc.generate("prompt", true);
        svc.generate("prompt");

        ArgumentCaptor<HttpEntity> captor = ArgumentCaptor.forClass(HttpEntity.class);
        verify(rest, times(2)).postForEntity(anyString(), captor.capture(), eq(String.class));
        Map<String, Object> jsonBody = (Map<String, Object>) captor.getAllValues().get(0).getBody();
        assertEquals(Map.of("type", "json_object"), jsonBody.get("response_format"));
        Map<String, Object> plainBody = (Map<String, Object>) captor.getAllValues().get(1).getBody();
        assertFalse(plainBody.containsKey("response_format"));
    }
}
