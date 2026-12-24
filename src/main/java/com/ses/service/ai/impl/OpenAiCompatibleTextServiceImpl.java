package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.security.OutboundUrlException;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.config.AiConfig;
import com.ses.service.ai.AiGenerationResult;
import com.ses.service.ai.AiProviderFailureException;
import com.ses.service.ai.AiTextService;
import com.ses.service.ai.CopilotProviderUsage;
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
import org.springframework.web.client.RestClientResponseException;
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
public class OpenAiCompatibleTextServiceImpl implements AiTextService,
        com.ses.service.ai.AiJsonModeTextService {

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
    public String effectiveModel() {
        String model = aiConfig.getModel();
        return model == null || model.isBlank() ? null : model.strip();
    }

    @Override
    public String effectiveDestinationHost() {
        try {
            String url = aiConfig.getApiUrl();
            String host = url == null || url.isBlank() ? null : java.net.URI.create(url.strip()).getHost();
            return host == null ? null : host.toLowerCase(java.util.Locale.ROOT);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    @Override
    public String generate(String prompt) {
        return generateWithUsage(prompt, aiConfig.getMaxTokens(), false).text();
    }

    @Override
    public String generate(String prompt, boolean requireJson) {
        return generateWithUsage(prompt, aiConfig.getMaxTokens(), requireJson).text();
    }

    @Override
    public AiGenerationResult generateWithUsage(String prompt, int maxOutputTokens) {
        return generateWithUsage(prompt, maxOutputTokens, false);
    }

    /**
     * 送信前の設定検査（#1189）。APIキー未設定・URL/モデル/許可host不足・
     * {@code AI_ALLOWED_HOST} とURL hostの不一致は、送る前に NOT_STARTED として止める。
     */
    @Override
    public void assertSendConfiguration() {
        String apiKey = aiConfig.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw AiProviderFailureException.notStarted(400, "error.ai.apiKeyNotSet");
        }
        String apiUrl = aiConfig.getApiUrl();
        String model = aiConfig.getModel();
        String allowedHost = aiConfig.getAllowedHost();
        if (apiUrl == null || apiUrl.isBlank() || model == null || model.isBlank()
                || allowedHost == null || allowedHost.isBlank()) {
            // URL・モデル・許可ホストのどれが欠けても送らない。値は出さない。
            log.error("OpenAI互換AIの設定が不足しています（ai.api-url / ai.model / ai.allowed-host）");
            throw AiProviderFailureException.notStarted(500, "error.ai.endpointNotAllowed");
        }
        try {
            outboundUrlGuard.validateExactHostHttpsUrl(apiUrl.strip(), Set.of(allowedHost.strip()));
        } catch (OutboundUrlException e) {
            log.error("AIエンドポイントURLが許可allowlistに適合しません: reason={}", e.getMessage());
            throw AiProviderFailureException.notStarted(500, "error.ai.endpointNotAllowed");
        }
    }

    /** JSONモード（AI-07）と用途別token上限・usage（AI-06）を1回のrequestで両立させる。 */
    @Override
    public AiGenerationResult generateWithUsage(String prompt, int maxOutputTokens, boolean requireJson) {
        // gatewayの事前検査後も設定が変わり得るため、送信直前に同じ検査を繰り返す（二重防御）。
        assertSendConfiguration();
        String apiKey = aiConfig.getApiKey();
        String apiUrl = aiConfig.getApiUrl();
        String model = aiConfig.getModel();
        String allowedHost = aiConfig.getAllowedHost();

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("model", model.strip());
        requestBody.put("messages", List.of(Map.of("role", "user", "content", prompt == null ? "" : prompt)));
        if (requireJson) {
            // #724 AI-07 JSONモード。応答がobjectになるため、用途schemaもobject前提にそろえている。
            requestBody.put("response_format", Map.of("type", "json_object"));
        }
        // 用途別の出力token上限（#724 AI-06。gatewayが ai.max-tokens-by-use-case から解決する）
        if (maxOutputTokens > 0) {
            requestBody.put("max_tokens", maxOutputTokens);
        }
        if (aiConfig.isThinkingDisabled() && isDeepSeek(model, allowedHost)) {
            // #815/#818 thinking tokenは出力上限に含まれ、提案文（1024）では本文JSONが
            // 切れて失敗した。通常用途は短いJSON・構造化解析のためthinkingを切る。
            // DeepSeek系の指定なので、未知パラメータを拒否し得る他providerへは送らない。
            requestBody.put("thinking", Map.of("type", "disabled"));
        }
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.setBearerAuth(apiKey);

        try {
            // postForObjectは3xx（リダイレクト非追跡）を例外にせず本文だけ返すため、
            // statusを見て2xx以外を成功にしない（#657）。
            org.springframework.http.ResponseEntity<String> response = aiRestTemplate.postForEntity(
                    apiUrl.strip(), new HttpEntity<>(requestBody, headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                log.error("OpenAI互換AI 想定外のstatus: status={} category=UNEXPECTED_STATUS model={} responseBytes={}",
                        response.getStatusCode().value(), GeminiTextServiceImpl.safeModelId(model),
                        GeminiTextServiceImpl.responseByteLength(response.getBody()));
                // #833 エラー応答にもusageがあれば監査へ残す（課金済みの分を落とさない）。
                throw new AiProviderFailureException(502, "error.ai.unexpected",
                        extractUsage(response.getBody()), response.getStatusCode().value());
            }
            return parseResponse(response.getBody(), requireJson, response.getStatusCode().value());
        } catch (HttpClientErrorException e) {
            int status = e.getStatusCode().value();
            log.error("OpenAI互換AI クライアントエラー: status={} category=CLIENT_ERROR model={} responseBytes={}",
                    status, GeminiTextServiceImpl.safeModelId(model),
                    GeminiTextServiceImpl.responseByteLength(e.getResponseBodyAsString()));
            throw new AiProviderFailureException(GeminiTextServiceImpl.clientErrorStatus(status),
                    GeminiTextServiceImpl.clientErrorMessageKey(status),
                    extractUsage(e.getResponseBodyAsString()), status,
                    GeminiTextServiceImpl.safeModelId(model));
        } catch (HttpServerErrorException e) {
            log.error("OpenAI互換AI サーバーエラー: status={} category=SERVER_ERROR responseBytes={}",
                    e.getStatusCode().value(),
                    GeminiTextServiceImpl.responseByteLength(e.getResponseBodyAsString()));
            throw new AiProviderFailureException(503, "error.ai.serverError",
                    extractUsage(e.getResponseBodyAsString()), e.getStatusCode().value());
        } catch (RestClientResponseException e) {
            // 未知の状態コード（UnknownHttpStatusCodeException等。4xx/5xxの既知区分に
            // 入らない応答）も応答を受け取っている。状態コードを運び、監査で
            // MAY_HAVE_BEEN_SENT（応答有無不明）にしない。本文・keyは出さない。
            int status = e.getStatusCode().value();
            log.error("OpenAI互換AI 未知のstatus応答: status={} category=UNKNOWN_STATUS model={} responseBytes={}",
                    status, GeminiTextServiceImpl.safeModelId(model),
                    GeminiTextServiceImpl.responseByteLength(e.getResponseBodyAsString()));
            if (status >= 400 && status <= 499) {
                throw new AiProviderFailureException(GeminiTextServiceImpl.clientErrorStatus(status),
                        GeminiTextServiceImpl.clientErrorMessageKey(status),
                        extractUsage(e.getResponseBodyAsString()), status,
                        GeminiTextServiceImpl.safeModelId(model));
            }
            if (status >= 500 && status <= 599) {
                throw new AiProviderFailureException(503, "error.ai.serverError",
                        extractUsage(e.getResponseBodyAsString()), status);
            }
            throw new AiProviderFailureException(502, "error.ai.unexpected",
                    extractUsage(e.getResponseBodyAsString()), status);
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

    /**
     * 本文が取れない応答（非JSON・choices空・contentが文字列でない・空文字）は
     * 空文字の「成功」にしない（#657。呼出側が空の提案文・解析結果として進んでしまう）。
     */
    private AiGenerationResult parseResponse(String json, boolean requireJson, int providerHttpStatus) {
        JsonNode root;
        try {
            root = json == null || json.isBlank() ? null : objectMapper.readTree(json);
        } catch (Exception e) {
            log.error("OpenAI互換AIレスポンスのパースに失敗しました: category=PARSE_ERROR");
            // #878 本文がJSONでなくてもHTTP応答は受け取っている。usageは読めないため
            // 実状態コードだけを監査区分用に運ぶ（200と推定せず、MAY_HAVE_BEEN_SENTにしない）。
            throw new AiProviderFailureException(500, "error.ai.parseError", null, providerHttpStatus);
        }
        // #833 解析に失敗しても、応答にusageがあれば監査RESULTへtokenを残す。
        CopilotProviderUsage usage = root == null ? null : parseUsage(root.path("usage"));
        JsonNode choices = root == null ? null : root.path("choices");
        if (choices != null && choices.isArray() && !choices.isEmpty()) {
            String finishReason = choices.get(0).path("finish_reason").asText("");
            if ("length".equals(finishReason)) {
                // #815 出力上限で切れたJSONを成功にしない（提案文等のJSON用途）。
                // テキスト用途（チャット）は切れた本文でも表示できるため失敗にせず、
                // 固定値のfinish_reasonだけをlogへ残す（本文は出さない）。
                if (requireJson) {
                    log.error("OpenAI互換AIの応答が出力上限で打ち切られました: category=OUTPUT_TRUNCATED"
                            + " finishReason=length responseBytes={}",
                            GeminiTextServiceImpl.responseByteLength(json));
                    throw new AiProviderFailureException(500, "error.ai.parseError", usage, providerHttpStatus);
                }
                log.warn("OpenAI互換AIの応答が出力上限で打ち切られました（テキスト用途は本文を返す）:"
                        + " category=OUTPUT_TRUNCATED finishReason=length responseBytes={}",
                        GeminiTextServiceImpl.responseByteLength(json));
            }
            JsonNode content = choices.get(0).path("message").path("content");
            // contentは文字列のほか、text partの配列で返るproviderもある（Geminiのpartsと同型）。
            String text = null;
            if (content.isTextual()) {
                text = content.asText();
            } else if (content.isArray()) {
                StringBuilder joined = new StringBuilder();
                for (JsonNode part : content) {
                    JsonNode partText = part.path("text");
                    if (partText.isTextual()) {
                        joined.append(partText.asText());
                    }
                }
                text = joined.toString();
            }
            if (text != null && !text.isBlank()) {
                return new AiGenerationResult(text, usage);
            }
            log.error("OpenAI互換AIから有効な応答テキストを取得できませんでした: category=PARSE_ERROR"
                    + " finishReason={} responseBytes={}",
                    safeFinishReason(finishReason), GeminiTextServiceImpl.responseByteLength(json));
            throw new AiProviderFailureException(500, "error.ai.parseError", usage, providerHttpStatus);
        }
        log.error("OpenAI互換AIから有効な応答テキストを取得できませんでした: category=PARSE_ERROR responseBytes={}",
                GeminiTextServiceImpl.responseByteLength(json));
        throw new AiProviderFailureException(500, "error.ai.parseError", usage, providerHttpStatus);
    }

    /** エラー応答本文からusageだけを best-effort で読む（#833）。読めなければnull。本文は保持しない。 */
    private CopilotProviderUsage extractUsage(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            return root == null ? null : parseUsage(root.path("usage"));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 応答の {@code usage} をtoken usageへ変換する（#724 AI-06）。
     * 欠落・型違い・負値は「計測なし」（null）とし、推定値で監査を埋めない。
     * reasoning tokenは {@code completion_tokens_details.reasoning_tokens} があれば拾う。
     */
    static CopilotProviderUsage parseUsage(JsonNode usage) {
        if (usage == null || !usage.isObject()) {
            return null;
        }
        Integer prompt = nonNegativeInt(usage.get("prompt_tokens"));
        Integer completion = nonNegativeInt(usage.get("completion_tokens"));
        if (prompt == null && completion == null) {
            return null;
        }
        Integer total = nonNegativeInt(usage.get("total_tokens"));
        Integer reasoning = nonNegativeInt(usage.path("completion_tokens_details").get("reasoning_tokens"));
        Integer cached = nonNegativeInt(usage.path("prompt_tokens_details").get("cached_tokens"));
        if (cached == null) {
            // #821 DeepSeekは prompt_cache_hit_tokens で返す。両形式を読む。
            cached = nonNegativeInt(usage.get("prompt_cache_hit_tokens"));
        }
        int promptTokens = prompt == null ? 0 : prompt;
        int completionTokens = completion == null ? 0 : completion;
        int totalTokens = total == null ? promptTokens + completionTokens : total;
        return new CopilotProviderUsage(promptTokens, completionTokens, totalTokens, reasoning, cached);
    }

    /** thinking無効化指定を送ってよいDeepSeek系か（model名または許可ホストで判定）。 */
    static boolean isDeepSeek(String model, String allowedHost) {
        return containsDeepSeek(model) || containsDeepSeek(allowedHost);
    }

    private static boolean containsDeepSeek(String value) {
        return value != null && value.toLowerCase(java.util.Locale.ROOT).contains("deepseek");
    }

    /** logへ出してよいfinish_reasonは固定の既知値だけ。それ以外は伏せる。 */
    private static String safeFinishReason(String finishReason) {
        return switch (finishReason == null ? "" : finishReason) {
            case "stop", "length", "content_filter", "tool_calls", "function_call" -> finishReason;
            default -> "-";
        };
    }

    private static Integer nonNegativeInt(JsonNode node) {
        if (node == null || !node.isIntegralNumber()) {
            return null;
        }
        long value = node.longValue();
        return value < 0 || value > Integer.MAX_VALUE ? null : (int) value;
    }
}
