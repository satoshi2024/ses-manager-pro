package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.security.OutboundUrlException;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.config.AiConfig;
import com.ses.service.ai.AiExternalSendApproval;
import com.ses.service.ai.AiGenerationResult;
import com.ses.service.ai.AiProviderFailureException;
import com.ses.service.ai.AiTextService;
import com.ses.service.ai.CopilotBoundedAiTextService;
import com.ses.service.ai.CopilotProviderResponse;
import com.ses.service.ai.CopilotProviderUsage;
import com.ses.service.ai.copilot.CopilotConfigSnapshot;
import com.ses.service.ai.copilot.CopilotInvocation;
import com.ses.service.ai.copilot.summary.ApprovedExternalSendCostPolicy;
import com.ses.service.ai.copilot.summary.CopilotSummaryPromptTemplate;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ses.service.ai.impl.CopilotBoundedHttpTransport.Response;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Autowired;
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

import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Gemini API を使ったAIテキスト生成サービス実装。
 * application.yml の ai.provider=gemini のときのみ有効。
 * APIキーはサーバー側設定（AiConfig.apiKey）から取得する。
 */
@Slf4j
@Service
@ConditionalOnProperty(name = "ai.provider", havingValue = "gemini")
public class GeminiTextServiceImpl implements CopilotBoundedAiTextService,
        com.ses.service.ai.AiJsonModeTextService {

    @Override
    public String providerId() {
        return "gemini";
    }

    /**
     * {@code ai.model} 未指定時の既定モデル（#661）。gemini-1.5-flash は提供終了で使えず、
     * gemini-2.5-flash も新規利用者には404だったため、実keyで利用確認できたモデルにする。
     * モデルの提供状況は変わるため、運用では {@code ai.model} の明示を推奨する。
     */
    static final String DEFAULT_MODEL = "gemini-3.5-flash";

    private static final String DEFAULT_API_URL =
            "https://generativelanguage.googleapis.com/v1beta/models/" + DEFAULT_MODEL + ":generateContent";

    /**
     * Gemini APIの許可ホスト（完全一致allowlist）。
     * サブドメイン詐称・別名・IPリテラル・任意ホストは全て拒否する。
     */
    static final Set<String> ALLOWED_HOSTS = Set.of("generativelanguage.googleapis.com");

    private final AiConfig aiConfig;
    private final RestTemplate aiRestTemplate;
    private final ObjectMapper objectMapper;
    private final OutboundUrlGuard outboundUrlGuard;
    private final CopilotBoundedHttpTransport copilotTransport;
    private final CopilotConfigSnapshot copilotConfigSnapshot;
    private final boolean syntheticLoopbackFixture;
    private final CopilotGeminiResponseParser copilotResponseParser;
    /**
     * 起動時に完全だった外部送信承認の決定ID。未承認・合成fixture・transportなしではnullで、
     * Copilot送信は固定deny-allのまま（config hashにもdeny-all markerを残す）。
     */
    private final String approvedDecisionId;
    /** 起動時に完全だった外部送信承認の承認内容digest。approvedDecisionIdと同時にnull/非nullになる。 */
    private final String approvedDigest;
    private final java.time.Clock approvalClock;
    /**
     * 送信直前の NF07 policy の再確認（NF07-NF08-LINK）に使う共有gate。手動構築（gateなし）ではnullで、
     * 承認済みの送信は固定deny-allのまま。
     */
    private final com.ses.service.ai.AiProductionApprovalGate approvalGate;

    @Autowired
    public GeminiTextServiceImpl(AiConfig aiConfig,
                                  @Qualifier("aiRestTemplate") RestTemplate aiRestTemplate,
                                  ObjectMapper objectMapper, OutboundUrlGuard outboundUrlGuard,
                                  CopilotBoundedHttpTransport copilotTransport,
                                  com.ses.service.ai.AiProductionApprovalGate approvalGate,
                                  java.time.Clock clock) {
        this(aiConfig, aiRestTemplate, objectMapper, outboundUrlGuard, copilotTransport, false,
                new CopilotGeminiResponseParser(), approvalGate, clock);
    }

    /** 手動構築の互換入口。本番DIは共有承認判定とClockを受け取る。 */
    public GeminiTextServiceImpl(AiConfig aiConfig,
                                  @Qualifier("aiRestTemplate") RestTemplate aiRestTemplate,
                                  ObjectMapper objectMapper,
                                  OutboundUrlGuard outboundUrlGuard,
                                  CopilotBoundedHttpTransport copilotTransport) {
        this(aiConfig, aiRestTemplate, objectMapper, outboundUrlGuard, copilotTransport, false);
    }

    /** package内合成loopback fixture専用。production DIからは呼び出せない。 */
    GeminiTextServiceImpl(AiConfig aiConfig, RestTemplate aiRestTemplate, ObjectMapper objectMapper,
                          OutboundUrlGuard outboundUrlGuard, CopilotBoundedHttpTransport copilotTransport,
                          boolean syntheticLoopbackFixture) {
        this(aiConfig, aiRestTemplate, objectMapper, outboundUrlGuard, copilotTransport,
                syntheticLoopbackFixture, new CopilotGeminiResponseParser());
    }

    /** package内テスト専用のparser clock seam。production DIからは利用しない。 */
    GeminiTextServiceImpl(AiConfig aiConfig, RestTemplate aiRestTemplate, ObjectMapper objectMapper,
                          OutboundUrlGuard outboundUrlGuard, CopilotBoundedHttpTransport copilotTransport,
                          boolean syntheticLoopbackFixture, CopilotGeminiResponseParser responseParser) {
        this(aiConfig, aiRestTemplate, objectMapper, outboundUrlGuard, copilotTransport,
                syntheticLoopbackFixture, responseParser, null, java.time.Clock.systemUTC());
    }

    private GeminiTextServiceImpl(AiConfig aiConfig, RestTemplate aiRestTemplate, ObjectMapper objectMapper,
                          OutboundUrlGuard outboundUrlGuard, CopilotBoundedHttpTransport copilotTransport,
                          boolean syntheticLoopbackFixture, CopilotGeminiResponseParser responseParser,
                          com.ses.service.ai.AiProductionApprovalGate approvalGate, java.time.Clock clock) {
        this.aiConfig = aiConfig;
        this.approvalClock = clock;
        this.approvalGate = approvalGate;
        this.aiRestTemplate = aiRestTemplate;
        this.objectMapper = objectMapper;
        this.outboundUrlGuard = outboundUrlGuard;
        this.copilotTransport = copilotTransport;
        this.syntheticLoopbackFixture = syntheticLoopbackFixture;
        this.copilotResponseParser = responseParser;
        if (syntheticLoopbackFixture && (copilotTransport == null || !copilotTransport.isTestLoopbackMode())) {
            throw new IllegalArgumentException("合成Gemini fixtureにはloopback transportが必要です");
        }
        com.ses.service.ai.AiProductionApprovalGate.AiExternalSendGateStatus shared =
                approvalGate == null ? null : approvalGate.startupExternalSendStatus();
        AiExternalSendApproval.Snapshot startupApproval = syntheticLoopbackFixture || copilotTransport == null
                ? null : approvalGate == null ? startupApproval(aiConfig, approvalClock)
                : shared == null ? null : shared.approval();
        this.approvedDecisionId = startupApproval == null ? null : startupApproval.decisionId();
        this.approvedDigest = startupApproval == null ? null : startupApproval.approvalDigest();
        this.copilotConfigSnapshot = captureCopilotConfig(aiConfig, syntheticLoopbackFixture);
    }

    /** legacyテスト互換用。bounded transportなしではCopilot呼出しをfail-closedにする。 */
    GeminiTextServiceImpl(AiConfig aiConfig, RestTemplate aiRestTemplate, ObjectMapper objectMapper,
                          OutboundUrlGuard outboundUrlGuard) {
        this.aiConfig = aiConfig;
        this.approvalClock = java.time.Clock.systemUTC();
        this.approvalGate = null;
        this.aiRestTemplate = aiRestTemplate;
        this.objectMapper = objectMapper;
        this.outboundUrlGuard = outboundUrlGuard;
        this.copilotTransport = null;
        this.syntheticLoopbackFixture = false;
        this.copilotResponseParser = new CopilotGeminiResponseParser();
        this.approvedDecisionId = null;
        this.approvedDigest = null;
        this.copilotConfigSnapshot = captureCopilotConfig(aiConfig, false);
    }

    @Override
    public String copilotModelId() {
        return copilotConfigSnapshot.modelId();
    }

    @Override
    public String copilotPromptVersion() {
        return CopilotSummaryPromptTemplate.VERSION + "-gemini-json-v1";
    }

    @Override
    public String copilotConfigHash() {
        return copilotConfigSnapshot.configHash();
    }

    @Override
    public String copilotCanonicalEndpoint() { return copilotConfigSnapshot.canonicalEndpoint(); }

    @Override
    public String generateCopilotSummary(String prompt, long deadlineNanos) {
        throw BusinessException.of(503, "COPILOT_INVOCATION_REQUIRED");
    }

    @Override
    public String generateCopilotSummary(String prompt, CopilotInvocation invocation) {
        return generateCopilotResponse(prompt, invocation).text();
    }

    @Override
    public CopilotProviderResponse generateCopilotResponse(String prompt, CopilotInvocation invocation) {
        assertDeadline(invocation == null ? 0 : invocation.deadlineNanos());
        if (copilotTransport == null || prompt == null || !invocation.identityMatchesSnapshot()
                || !sameSnapshot(copilotConfigSnapshot, invocation.configSnapshot())
                || !"gemini".equals(invocation.expectedProvider())
                || !copilotConfigSnapshot.modelId().equals(invocation.expectedModel())
                || !copilotPromptVersion().equals(invocation.expectedPromptVersion())
                || !copilotConfigSnapshot.configHash().equals(invocation.expectedConfigHash())) {
            throw BusinessException.of(503, "COPILOT_EXECUTION_SNAPSHOT_INVALID");
        }
        if (!allowsDispatch(invocation)) {
            throw BusinessException.of(503, "COPILOT_COST_UNKNOWN");
        }
        String apiKey = aiConfig.getApiKey();
        if (apiKey == null || apiKey.isBlank()) throw BusinessException.of(503, "COPILOT_API_KEY_UNAVAILABLE");
        boolean responseReceived = false;
        try {
            java.net.URI endpoint = java.net.URI.create(geminiEndpoint(copilotConfigSnapshot.canonicalEndpoint(),
                    copilotConfigSnapshot.modelId()));
            if (!syntheticLoopbackFixture) {
                outboundUrlGuard.validateExactHostHttpsUrl(endpoint.toString(), ALLOWED_HOSTS);
            }
            ObjectNode request = objectMapper.createObjectNode();
            request.putArray("contents").addObject().putArray("parts").addObject().put("text", prompt);
            ObjectNode generation = request.putObject("generationConfig");
            generation.put("maxOutputTokens", copilotConfigSnapshot.maxOutputTokens());
            generation.put("responseMimeType", "application/json");
            assertDeadline(invocation.deadlineNanos());
            byte[] body = objectMapper.writeValueAsBytes(request);
            assertDeadline(invocation.deadlineNanos());
            Response response = copilotTransport.postGemini(endpoint, body, invocation.deadlineNanos(), apiKey);
            responseReceived = true;
            if (response.statusCode() == 429) {
                throw BusinessException.of(429, "COPILOT_PROVIDER_429");
            }
            if (response.statusCode() < 200 || response.statusCode() >= 300
                    || !isJsonContentType(response.contentType())) {
                throw BusinessException.of(502, "COPILOT_PROVIDER_RESPONSE_REJECTED");
            }
            try {
                CopilotGeminiResponseParser.ValidatedEnvelope envelope = copilotResponseParser.parseEnvelope(
                        response.body(), invocation.deadlineNanos());
                copilotResponseParser.validateInnerSummary(envelope, invocation.deadlineNanos(),
                        invocation.expectedQueryId());
                return new CopilotProviderResponse(envelope.summaryJson(), toProviderUsage(envelope.usage()));
            } catch (CopilotGeminiResponseParser.ValidatedEnvelopeFailure ex) {
                throw new com.ses.service.ai.CopilotExecutionFailure(ex.getMessage(),
                        invocation.preflightCostEvidence(), new com.ses.service.ai.copilot.summary.DispatchOutcome(
                        com.ses.service.ai.copilot.summary.DispatchOutcome.State.RESPONSE_RECEIVED,
                        "PROVIDER_RESPONSE_RECEIVED"), toProviderUsage(ex.usage()));
            }
        } catch (CopilotTransportFailure ex) {
            throw new com.ses.service.ai.CopilotExecutionFailure(ex.reasonCode(),
                    invocation.preflightCostEvidence(), ex.outcome());
        } catch (com.ses.service.ai.CopilotExecutionFailure ex) {
            throw ex;
        } catch (BusinessException ex) {
            if (responseReceived) {
                throw new com.ses.service.ai.CopilotExecutionFailure(ex.getMessage(),
                        invocation.preflightCostEvidence(), new com.ses.service.ai.copilot.summary.DispatchOutcome(
                        com.ses.service.ai.copilot.summary.DispatchOutcome.State.RESPONSE_RECEIVED,
                        "PROVIDER_RESPONSE_RECEIVED"));
            }
            throw ex;
        } catch (OutboundUrlException ex) {
            throw BusinessException.of(503, "COPILOT_DESTINATION_REJECTED");
        } catch (Exception ex) {
            if (responseReceived) {
                throw new com.ses.service.ai.CopilotExecutionFailure("COPILOT_PROVIDER_RESPONSE_REJECTED",
                        invocation.preflightCostEvidence(), new com.ses.service.ai.copilot.summary.DispatchOutcome(
                        com.ses.service.ai.copilot.summary.DispatchOutcome.State.RESPONSE_RECEIVED,
                        "PROVIDER_RESPONSE_RECEIVED"));
            }
            throw BusinessException.of(502, "COPILOT_PROVIDER_RESPONSE_REJECTED");
        }
    }

    private boolean allowsDispatch(CopilotInvocation invocation) {
        var evidence = invocation.preflightCostEvidence();
        // 本番adapterは署名済み承認に束縛した証拠だけを受理する。承認がなければ固定deny-all。
        if (!syntheticLoopbackFixture) return allowsApprovedDispatch(evidence);
        return evidence.dispatchAllowed()
                && "synthetic-loopback-test-v1".equals(evidence.policyId())
                && "synthetic-loopback-proof-v1".equals(evidence.proofIdentity())
                && evidence.costState() == com.ses.service.ai.copilot.summary.CopilotCostState.UPPER_BOUND
                && evidence.dispatchOutcome().state()
                == com.ses.service.ai.copilot.summary.DispatchOutcome.State.NOT_STARTED;
    }

    /**
     * gatewayの承認policyが発行した上限証拠か、送信直前に再確認する（gateway迂回の多層防御）。
     * 現在の承認設定が完全で起動時の決定ID・承認内容digestと一致し、proof identity・config hash・1回上限が整合する
     * 場合だけ許可する。同じ決定IDのまま承認内容（上限・用途・期限等）を差し替えた設定はdigestの不一致で拒否する。
     * 最後に、承認設定の {@code nf07-policy-id} が指す NF07 policy が現行で有効かを共有gateで再確認する
     * （NF07-NF08-LINK。gateなし・tenantなし・NF07の拒否は全て送信しない）。
     */
    private boolean allowsApprovedDispatch(com.ses.service.ai.copilot.summary.PreflightCostEvidence evidence) {
        if (approvedDecisionId == null || approvedDigest == null || aiConfig == null
                || !aiConfig.isExternalSendEnabled()) {
            return false;
        }
        AiExternalSendApproval.Evaluation live = AiExternalSendApproval.evaluate(aiConfig,
                AiExternalSendApproval.businessDate(approvalClock));
        if (!live.complete() || !approvedDecisionId.equals(live.snapshot().decisionId())
                || !approvedDigest.equals(live.snapshot().approvalDigest())
                || !live.snapshot().model().equals(copilotConfigSnapshot.modelId())
                || !live.snapshot().permitsPurpose(com.ses.service.ai.AiGatewayRequest.USE_COPILOT)
                || !ALLOWED_HOSTS.contains(live.snapshot().destinationHost())) {
            return false;
        }
        return evidence.dispatchAllowed()
                && ApprovedExternalSendCostPolicy.POLICY_ID.equals(evidence.policyId())
                && ApprovedExternalSendCostPolicy.proofIdentity(approvedDecisionId, approvedDigest)
                        .equals(evidence.proofIdentity())
                && copilotConfigSnapshot.configHash().equals(evidence.configIdentity())
                && evidence.costState() == com.ses.service.ai.copilot.summary.CopilotCostState.UPPER_BOUND
                && evidence.upperBoundYen() != null
                && evidence.upperBoundYen() <= live.snapshot().costLimit().perRequestYen()
                && evidence.dispatchOutcome().state()
                == com.ses.service.ai.copilot.summary.DispatchOutcome.State.NOT_STARTED
                && privacyPolicyPermits(live.snapshot());
    }

    /** NF07-NF08-LINK の送信直前の再確認。gateなし・実行tenantなしは拒否する。 */
    private boolean privacyPolicyPermits(AiExternalSendApproval.Snapshot approval) {
        if (approvalGate == null) {
            return false;
        }
        String tenantId;
        try {
            tenantId = com.ses.service.accounting.AccountingTenantContextHolder.requireTenantContext();
        } catch (RuntimeException missingTenant) {
            return false;
        }
        return approvalGate.externalSendPrivacyPolicyPermits(tenantId, approval,
                com.ses.service.ai.AiExternalSendPrivacyPolicyCheck.Stage.ADAPTER);
    }

    /** 起動時の承認snapshot。external-send無効・承認不完全（失効・digest不一致を含む）ならnull。 */
    private static AiExternalSendApproval.Snapshot startupApproval(AiConfig config, java.time.Clock clock) {
        if (config == null || !config.isExternalSendEnabled()) {
            return null;
        }
        AiExternalSendApproval.Evaluation evaluation = AiExternalSendApproval.evaluate(config,
                AiExternalSendApproval.businessDate(clock));
        return evaluation.complete() ? evaluation.snapshot() : null;
    }

    private static CopilotProviderUsage toProviderUsage(CopilotGeminiResponseParser.UsageMetadata usage) {
        return usage == null ? null : new CopilotProviderUsage(usage.promptTokenCount(),
                usage.candidateTokenCount(), usage.totalTokenCount(), usage.thoughtsTokenCount(),
                usage.cachedContentTokenCount());
    }

    private CopilotConfigSnapshot captureCopilotConfig(AiConfig config, boolean testFixture) {
        String model = config == null || config.getModel() == null || config.getModel().isBlank()
                ? DEFAULT_MODEL : config.getModel();
        String endpoint = config == null ? "" : config.getApiUrl();
        int tokens = config == null ? 0 : Math.max(0, config.getMaxTokens());
        String promptVersion = CopilotSummaryPromptTemplate.VERSION + "-gemini-json-v1";
        String canonical = canonicalGeminiBase(endpoint, testFixture);
        // 承認済み構成ではartifact identityを決定IDと承認内容digestへ束縛する
        // （決定の差替え・同じ決定IDでの承認内容の変更にはartifact再登録が必要）。
        String costPolicyMarker = testFixture || approvedDecisionId == null || approvedDigest == null
                ? "production-deny-all-v1"
                : ApprovedExternalSendCostPolicy.POLICY_ID + ":" + approvedDecisionId + ":" + approvedDigest;
        String hash = sha256(String.join("\n", "gemini", canonical, model, promptVersion,
                CopilotSummaryPromptTemplate.OUTPUT_SCHEMA_VERSION, Integer.toString(tokens),
                "json-envelope-parser-v1", costPolicyMarker));
        return new CopilotConfigSnapshot("gemini", "gemini", canonical, model, promptVersion, hash, tokens);
    }

    private static String canonicalGeminiBase(String configured, boolean testFixture) {
        if (configured == null || configured.isBlank()) {
            return testFixture ? "UNSAFE_ENDPOINT" : "https://generativelanguage.googleapis.com";
        }
        try {
            java.net.URI uri = java.net.URI.create(configured.trim());
            if (testFixture) {
                if (!"http".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                        || !uri.getHost().toLowerCase(java.util.Locale.ROOT).endsWith(".test")
                        || uri.getPort() <= 0 || uri.getUserInfo() != null || uri.getQuery() != null
                        || uri.getFragment() != null || (uri.getRawPath() != null && !uri.getRawPath().isEmpty()
                        && !"/".equals(uri.getRawPath()))) {
                    return "UNSAFE_ENDPOINT";
                }
                return "http://" + uri.getHost().toLowerCase(java.util.Locale.ROOT) + ":" + uri.getPort();
            }
            if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                    || !"generativelanguage.googleapis.com".equalsIgnoreCase(uri.getHost())
                    || uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null
                    || (uri.getPort() != -1 && uri.getPort() != 443)) return "UNSAFE_ENDPOINT";
            String path = uri.getRawPath() == null ? "" : uri.getRawPath();
            if (!path.isEmpty() && !"/".equals(path)) return "UNSAFE_ENDPOINT";
            return "https://generativelanguage.googleapis.com";
        } catch (RuntimeException ex) { return "UNSAFE_ENDPOINT"; }
    }

    private String geminiEndpoint(String base, String model) {
        boolean validBase;
        if (syntheticLoopbackFixture) {
            try {
                java.net.URI uri = java.net.URI.create(base);
                validBase = "http".equals(uri.getScheme()) && uri.getHost() != null
                        && uri.getHost().toLowerCase(java.util.Locale.ROOT).endsWith(".test")
                        && uri.getPort() > 0 && uri.getUserInfo() == null && uri.getQuery() == null
                        && uri.getFragment() == null && (uri.getRawPath() == null || uri.getRawPath().isEmpty());
            } catch (RuntimeException ex) {
                validBase = false;
            }
        } else {
            validBase = "https://generativelanguage.googleapis.com".equals(base);
        }
        if (!validBase || model == null || !model.matches("[A-Za-z0-9._-]{1,128}")) {
            throw BusinessException.of(503, "COPILOT_DESTINATION_REJECTED");
        }
        return base + "/v1beta/models/" + model + ":generateContent";
    }

    private static boolean sameSnapshot(CopilotConfigSnapshot left, CopilotConfigSnapshot right) {
        return left.equals(right);
    }

    private static void assertDeadline(long deadline) {
        if (deadline <= System.nanoTime()) throw BusinessException.of(504, "COPILOT_DEADLINE_EXCEEDED");
    }

    private static boolean isJsonContentType(String contentType) {
        if (contentType == null) return false;
        int parameters = contentType.indexOf(';');
        String mediaType = (parameters < 0 ? contentType : contentType.substring(0, parameters)).trim();
        return "application/json".equalsIgnoreCase(mediaType);
    }

    private static String sha256(String value) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        } catch (Exception ex) { throw new IllegalStateException("Copilot identity hash failed"); }
    }

    /**
     * 通常用途の宛先URLの決定（設定値があれば使用。なければ既定Gemini URL）。
     * 送信・監査のmodel/host・エラー文言が同じURLから決まるよう、ここを唯一の正本にする（#657）。
     * {@code ai.api-url} に {@code :generateContent} まで書かれていれば、URL内嵌のmodelが
     * {@code ai.model} より優先される（従来の送信挙動のまま）。
     */
    private String resolvedApiUrl() {
        String model = aiConfig.getModel();
        if (aiConfig.getApiUrl() != null && !aiConfig.getApiUrl().isBlank()) {
            String base = aiConfig.getApiUrl().stripTrailing();
            return base.contains(":generateContent") ? base
                    : base + "/" + (model != null && !model.isBlank() ? model : DEFAULT_MODEL) + ":generateContent";
        }
        return model != null && !model.isBlank()
                ? "https://generativelanguage.googleapis.com/v1beta/models/" + model + ":generateContent"
                : DEFAULT_API_URL;
    }

    @Override
    public String effectiveModel() {
        String url = resolvedApiUrl();
        int suffix = url.indexOf(":generateContent");
        String before = suffix < 0 ? url : url.substring(0, suffix);
        int slash = before.lastIndexOf('/');
        String model = slash < 0 ? "" : before.substring(slash + 1).strip();
        return model.isBlank() ? DEFAULT_MODEL : model;
    }

    @Override
    public String effectiveDestinationHost() {
        try {
            String host = java.net.URI.create(resolvedApiUrl()).getHost();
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
     * 送信前の設定検査（#1189）。APIキー未設定・宛先URLがallowlist外の場合は、
     * 送る前に NOT_STARTED として止める。
     */
    @Override
    public void assertSendConfiguration() {
        String apiKey = aiConfig.getApiKey();
        if (apiKey == null || apiKey.isBlank()) {
            throw AiProviderFailureException.notStarted(400, "error.ai.apiKeyNotSet");
        }
        // SSRF対策: 宛先URLをallowlistで検証する（HTTPS/ホスト完全一致/443のみ）。
        // 設定で ai.api-url を差し替えられても、既知ホスト以外へは送信しない（fail-closed）。
        try {
            outboundUrlGuard.validateExactHostHttpsUrl(resolvedApiUrl(), ALLOWED_HOSTS);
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
        String apiUrl = resolvedApiUrl();

        // リクエストボディ構築
        Map<String, Object> part = new HashMap<>();
        part.put("text", prompt);
        Map<String, Object> content = new HashMap<>();
        content.put("parts", Collections.singletonList(part));
        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("contents", Collections.singletonList(content));

        // 用途別token上限（#724 AI-06。gatewayが ai.max-tokens-by-use-case から解決する）と
        // JSONモード（#724 AI-07）があれば generationConfig へ付加する。
        // requireJsonの用途ではCopilot経路と同じくresponseMimeTypeでJSON応答を指定する。
        if (maxOutputTokens > 0 || requireJson) {
            Map<String, Object> genConfig = new HashMap<>();
            if (maxOutputTokens > 0) {
                genConfig.put("maxOutputTokens", maxOutputTokens);
            }
            if (requireJson) {
                genConfig.put("responseMimeType", "application/json");
            }
            requestBody.put("generationConfig", genConfig);
        }

        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set("x-goog-api-key", apiKey);

        HttpEntity<Map<String, Object>> entity = new HttpEntity<>(requestBody, headers);

        try {
            // postForObjectは3xx（リダイレクト非追跡）を例外にせず本文だけ返すため、
            // statusを見て2xx以外を成功にしない（OpenAI互換実装と同型）。
            org.springframework.http.ResponseEntity<String> response =
                    aiRestTemplate.postForEntity(apiUrl, entity, String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                log.error("Gemini API 想定外のstatus: status={} category=UNEXPECTED_STATUS model={} responseBytes={}",
                        response.getStatusCode().value(), safeModelId(effectiveModel()),
                        responseByteLength(response.getBody()));
                // エラー応答にもusageMetadataがあれば監査へ残す（課金済みの分を落とさない）。
                throw new AiProviderFailureException(502, "error.ai.unexpected",
                        extractUsage(response.getBody()), response.getStatusCode().value());
            }
            return parseGeminiResponse(response.getBody(), response.getStatusCode().value(), requireJson);
        } catch (HttpClientErrorException e) {
            // provider 応答本文・例外メッセージは一切出さない（REV-B2.2-P2-002）。
            // responseSha256 は機微応答の安定指紋になるため記録しない。
            int providerStatus = e.getStatusCode().value();
            // #661 管理者が原因を分かるよう、statusとモデル名（秘密値ではない）だけを残し、
            // 利用者向け文言もモデル不可・認証・上限で分ける。本文・keyは出さない。
            String effectiveModel = effectiveModel();
            log.error("Gemini API クライアントエラー: status={} category={} model={} responseBytes={}",
                    providerStatus, "CLIENT_ERROR", safeModelId(effectiveModel),
                    responseByteLength(e.getResponseBodyAsString()));
            // #833 エラー応答にもusageMetadataがあれば監査へ残す。
            throw new AiProviderFailureException(clientErrorStatus(providerStatus),
                    clientErrorMessageKey(providerStatus),
                    extractUsage(e.getResponseBodyAsString()), providerStatus,
                    safeModelId(effectiveModel));
        } catch (HttpServerErrorException e) {
            log.error("Gemini API サーバーエラー: status={} category={} responseBytes={}",
                    e.getStatusCode().value(), "SERVER_ERROR",
                    responseByteLength(e.getResponseBodyAsString()));
            throw new AiProviderFailureException(503, "error.ai.serverError",
                    extractUsage(e.getResponseBodyAsString()), e.getStatusCode().value());
        } catch (RestClientResponseException e) {
            // 未知の状態コード（UnknownHttpStatusCodeException等。4xx/5xxの既知区分に
            // 入らない応答）も応答を受け取っている。状態コードを運び、監査で
            // MAY_HAVE_BEEN_SENT（応答有無不明）にしない。本文・keyは出さない。
            int providerStatus = e.getStatusCode().value();
            log.error("Gemini API 未知のstatus応答: status={} category={} model={} responseBytes={}",
                    providerStatus, "UNKNOWN_STATUS", safeModelId(effectiveModel()),
                    responseByteLength(e.getResponseBodyAsString()));
            if (providerStatus >= 400 && providerStatus <= 499) {
                throw new AiProviderFailureException(clientErrorStatus(providerStatus),
                        clientErrorMessageKey(providerStatus),
                        extractUsage(e.getResponseBodyAsString()), providerStatus,
                        safeModelId(effectiveModel()));
            }
            if (providerStatus >= 500 && providerStatus <= 599) {
                throw new AiProviderFailureException(503, "error.ai.serverError",
                        extractUsage(e.getResponseBodyAsString()), providerStatus);
            }
            throw new AiProviderFailureException(502, "error.ai.unexpected",
                    extractUsage(e.getResponseBodyAsString()), providerStatus);
        } catch (RestClientException e) {
            log.error("Gemini API 呼び出し失敗（ネットワーク）: category={} errorType={}",
                    "NETWORK_ERROR", e.getClass().getName());
            throw BusinessException.of(503, "error.ai.networkError");
        } catch (BusinessException e) {
            // parseGeminiResponse 等で既に分類・ログ済みの業務例外は再ラップしない（REV-B2.3-P2-001）
            throw e;
        } catch (Exception e) {
            log.error("Gemini API 呼び出し失敗（予期しないエラー）: category={} errorType={}",
                    "UNEXPECTED_ERROR", e.getClass().getName());
            throw BusinessException.of(500, "error.ai.unexpected");
        }
    }

    /**
     * 本文が取れない応答（非JSON・candidates空・parts空・textが空）は空文字の
     * 「成功」にせず解析失敗にする（OpenAI互換実装と統一。呼出側が空の提案文・
     * 解析結果・チャット回答として進んでしまうため）。usageと実HTTP状態コードは
     * 例外に載せ、監査RESULTへ残す（状態コードを200と推定しない）。
     */
    private AiGenerationResult parseGeminiResponse(String jsonResponse, int providerHttpStatus,
                                                   boolean requireJson) {
        // #833 解析途中で失敗しても、読み取れたusageは監査RESULTへ残す。
        CopilotProviderUsage usage = null;
        try {
            JsonNode root = jsonResponse == null || jsonResponse.isBlank()
                    ? null : objectMapper.readTree(jsonResponse);
            usage = root == null ? null : parseUsageMetadata(root.path("usageMetadata"));
            JsonNode candidates = root == null ? null : root.path("candidates");
            if (candidates != null && candidates.isArray() && candidates.size() > 0) {
                // 出力上限で切れたJSONを成功にしない（OpenAI互換のfinish_reason=lengthと同型）。
                // テキスト用途は切れた本文でも表示できるため失敗にしない。
                if (requireJson && "MAX_TOKENS".equals(
                        candidates.get(0).path("finishReason").asText(""))) {
                    log.error("Gemini APIの応答が出力上限で打ち切られました: category=OUTPUT_TRUNCATED"
                            + " finishReason=MAX_TOKENS responseBytes={}",
                            responseByteLength(jsonResponse));
                    throw new AiProviderFailureException(500, "error.ai.parseError", usage,
                            providerHttpStatus);
                }
                JsonNode parts = candidates.get(0).path("content").path("parts");
                if (parts.isArray() && parts.size() > 0) {
                    // 本文は複数partに分かれて返ることがある。thought partは本文ではないため
                    // 除き、残りのtext partを連結する（先頭partだけ見ると本文を取りこぼす）。
                    StringBuilder text = new StringBuilder();
                    for (JsonNode part : parts) {
                        if (part.path("thought").asBoolean(false)) {
                            continue;
                        }
                        JsonNode partText = part.path("text");
                        if (partText.isTextual()) {
                            text.append(partText.asText());
                        }
                    }
                    if (!text.toString().isBlank()) {
                        return new AiGenerationResult(text.toString(), usage);
                    }
                }
            }
            log.error("Gemini APIから有効な応答テキストを取得できませんでした: category=PARSE_ERROR responseBytes={}",
                    responseByteLength(jsonResponse));
            throw new AiProviderFailureException(500, "error.ai.parseError", usage, providerHttpStatus);
        } catch (AiProviderFailureException e) {
            throw e;
        } catch (Exception e) {
            log.error("Gemini APIレスポンスのパースに失敗しました: category={}", "PARSE_ERROR");
            throw new AiProviderFailureException(500, "error.ai.parseError", usage, providerHttpStatus);
        }
    }

    /** エラー応答本文からusageMetadataだけを best-effort で読む（#833）。読めなければnull。 */
    private CopilotProviderUsage extractUsage(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode root = objectMapper.readTree(body);
            return root == null ? null : parseUsageMetadata(root.path("usageMetadata"));
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * 応答の {@code usageMetadata} をtoken usageへ変換する（#724 AI-06）。
     * 欠落・型違い・負値は「計測なし」（null）とし、推定値で監査を埋めない。
     * totalTokenCount が無ければ入力+出力+thinkingの合計を使う。
     */
    static CopilotProviderUsage parseUsageMetadata(JsonNode usage) {
        if (usage == null || !usage.isObject()) {
            return null;
        }
        Integer prompt = nonNegativeInt(usage.get("promptTokenCount"));
        Integer candidates = nonNegativeInt(usage.get("candidatesTokenCount"));
        if (prompt == null && candidates == null) {
            return null;
        }
        Integer thoughts = nonNegativeInt(usage.get("thoughtsTokenCount"));
        Integer cached = nonNegativeInt(usage.get("cachedContentTokenCount"));
        Integer total = nonNegativeInt(usage.get("totalTokenCount"));
        int promptTokens = prompt == null ? 0 : prompt;
        int candidateTokens = candidates == null ? 0 : candidates;
        int totalTokens = total == null
                ? promptTokens + candidateTokens + (thoughts == null ? 0 : thoughts)
                : total;
        return new CopilotProviderUsage(promptTokens, candidateTokens, totalTokens, thoughts, cached);
    }

    private static Integer nonNegativeInt(JsonNode node) {
        if (node == null || !node.isIntegralNumber()) {
            return null;
        }
        long value = node.longValue();
        return value < 0 || value > Integer.MAX_VALUE ? null : (int) value;
    }

    /**
     * provider の 4xx を利用者へ返す status に変換する。provider の 4xx は本サーバーが送った要求への応答で、利用者の要求の誤りでは
     * ないため、429（流量制限。従来どおり429）以外は 502（SYSTEM）にする。401 を返すと画面がログイン切れとして扱い利用者を
     * ログイン画面へ戻し、415 等を返すと本サーバーの連携の不具合が業務エラーに見えて SYSTEM の監視から漏れる（RB-NF02 review P3-1）。
     * 共有の {@code SafeErrorPolicy} には例外を足さず、ここで丸める。provider の status は log にだけ残す。
     */
    static int clientErrorStatus(int providerStatus) {
        return providerStatus == 429 ? 429 : 502;
    }

    /**
     * provider 4xx の利用者向け文言キー（#661）。404はモデル名の誤り・提供終了が典型で、
     * 「クライアントエラー」だけでは管理者が直す場所（{@code ai.model}）が分からない。
     * 応答本文は使わないため、分類はstatusだけに依る。
     */
    static String clientErrorMessageKey(int providerStatus) {
        return switch (providerStatus) {
            case 404 -> "error.ai.modelUnavailable";
            case 401, 403 -> "error.ai.authError";
            case 429 -> "error.ai.quota";
            default -> "error.ai.clientError";
        };
    }

    /** ログ・文言へ出してよいモデル名。想定外の文字を含む設定値は出さない。 */
    static String safeModelId(String model) {
        return model != null && model.strip().matches("[A-Za-z0-9._:/-]{1,128}") ? model.strip() : "-";
    }

    /** 応答本文はログに出さず、長さのみ返す。 */
    static int responseByteLength(String body) {
        if (body == null) {
            return 0;
        }
        return body.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
}
