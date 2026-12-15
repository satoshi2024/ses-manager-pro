package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.security.OutboundUrlException;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.config.AiConfig;
import com.ses.service.ai.AiTextService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestTemplate;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * OpenAI互換 Chat Completions API のテキスト生成実装（#657）。
 *
 * <p>{@code ai.provider=openai-compatible} のときのみ有効。宛先・モデル・keyは設定
 * （{@code ai.api-url} は Chat Completions の完全なURL、{@code ai.model}、{@code ai.api-key}）で指定し、
 * 既定値で外部へ送ることはしない。許可ホスト {@code ai.allowed-host} はURLから導出せず独立に明示され、
 * HTTPS・ホスト完全一致・443 を {@link OutboundUrlGuard} で送信直前に検証する（Gemini実装と同じfail-closed）。
 * タイムアウトは {@code aiRestTemplate}（接続5秒・読取60秒・リダイレクト非追跡）にそろえ、
 * prompt・応答本文・keyはログに出さない。</p>
 *
 * <p>経営Copilotの bounded 送信（{@code CopilotBoundedAiTextService}）は実装しない。そのため本provider
 * 指定時、Copilotは bounded provider 不在として安全に無効のままになる（#657「やらないこと」）。
 * 通常用途の外部送信可否自体は {@code AiExecutionGateway} の最終gateが決め、本クラスはgateを持たない。</p>
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "ai.provider", havingValue = "openai-compatible")
public class OpenAiCompatibleTextServiceImpl implements AiTextService {

    private final AiConfig aiConfig;
    private final RestTemplate aiRestTemplate;
    private final ObjectMapper objectMapper;
    private final OutboundUrlGuard outboundUrlGuard;

    public OpenAiCompatibleTextServiceImpl(AiConfig aiConfig,
                                           @Qualifier("aiRestTemplate") RestTemplate aiRestTemplate,
                                           ObjectMapper objectMapper, OutboundUrlGuard outboundUrlGuard) {
        this.aiConfig = aiConfig;
        this.aiRestTemplate = aiRestTemplate;
        this.objectMapper = objectMapper;
        this.outboundUrlGuard = outboundUrlGuard;
    }

    @Override
    public String providerId() {
        return "openai-compatible";
    }

    @Override
    public String generate(String prompt) {
        String apiKey = aiConfig.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw BusinessException.of("error.ai.apiKeyNotSet");
        }
        String apiUrl = aiConfig.getApiUrl();
        String model = aiConfig.getModel();
        String allowedHost = aiConfig.getAllowedHost();
        if (apiUrl == null || apiUrl.isBlank() || model == null || model.isBlank()
                || allowedHost == null || allowedHost.isBlank()) {
            // URL・モデル・許可ホストのどれが欠けても送らない。値は出さない。
            log.error("OpenAI互換AIの設定が不足しています（ai.api-url / ai.model / ai.allowed-host）");
            throw BusinessException.of(500, "error.ai.endpointNotAllowed");
        }
        try {
            outboundUrlGuard.validateExactHostHttpsUrl(apiUrl.strip(), Set.of(allowedHost.strip()));
        } catch (OutboundUrlException e) {
            log.error("AIエンドポイントURLが許可allowlistに適合しません: reason={}", e.getMessage());
            throw BusinessException.of(500, "error.ai.endpointNotAllowed");
        }

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("model", model.strip());
        requestBody.put("messages", List.of(Map.of("role", "user", "content", prompt == null ? "" : prompt)));
        if (aiConfig.getMaxTokens() > 0) {
            requestBody.put("max_tokens", aiConfig.getMaxTokens());
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);

        try {
            String json = aiRestTemplate.postForObject(apiUrl.strip(),
                    new HttpEntity<>(requestBody, headers), String.class);
            return parseResponse(json);
        } catch (HttpClientErrorException e) {
            int status = e.getStatusCode().value();
            log.error("OpenAI互換AI クライアントエラー: status={} category=CLIENT_ERROR model={} responseBytes={}",
                    status, GeminiTextServiceImpl.safeModelId(model),
                    GeminiTextServiceImpl.responseByteLength(e.getResponseBodyAsString()));
            throw BusinessException.of(GeminiTextServiceImpl.clientErrorStatus(status),
                    GeminiTextServiceImpl.clientErrorMessageKey(status),
                    GeminiTextServiceImpl.safeModelId(model));
        } catch (HttpServerErrorException e) {
            log.error("OpenAI互換AI サーバーエラー: status={} category=SERVER_ERROR responseBytes={}",
                    e.getStatusCode().value(),
                    GeminiTextServiceImpl.responseByteLength(e.getResponseBodyAsString()));
            throw BusinessException.of(503, "error.ai.serverError");
        } catch (RestClientException e) {
            log.error("OpenAI互換AI 呼び出し失敗（ネットワーク）: category=NETWORK_ERROR errorType={}",
                    e.getClass().getName());
            throw BusinessException.of(503, "error.ai.networkError");
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("OpenAI互換AI 呼び出し失敗（予期しないエラー）: category=UNEXPECTED_ERROR errorType={}",
                    e.getClass().getName());
            throw BusinessException.of(500, "error.ai.unexpected");
        }
    }

    private String parseResponse(String json) {
        try {
            JsonNode choices = objectMapper.readTree(json).path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                JsonNode content = choices.get(0).path("message").path("content");
                if (content.isTextual()) {
                    return content.asText();
                }
            }
            log.warn("OpenAI互換AIから有効な応答テキストを取得できませんでした");
            return "";
        } catch (Exception e) {
            log.error("OpenAI互換AIレスポンスのパースに失敗しました: category=PARSE_ERROR");
            throw BusinessException.of(500, "error.ai.parseError");
        }
    }
}
