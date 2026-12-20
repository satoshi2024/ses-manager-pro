package com.ses.service.ai;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.config.AiConfig;
import com.ses.entity.AuditLog;
import com.ses.mapper.AiArtifactVersionMapper;
import com.ses.mapper.AiRecommendationRunMapper;
import com.ses.mapper.AuditLogMapper;
import com.ses.service.AuditLogService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import com.ses.service.ai.copilot.CopilotFeatureGate;
import com.ses.service.ai.copilot.parameter.CopilotQueryParameters;
import com.ses.service.ai.copilot.scope.EffectiveScopeSnapshot;
import com.ses.service.ai.copilot.scope.EffectiveScopeSnapshotFactory;
import com.ses.service.ai.impl.AiExecutionGatewayImpl;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * #724 AI-06 受入れ基準: 監査にtoken数が残る／上限超過は外部へ送らず429で監査に理由が残る／
 * 用途別の出力token上限がproviderへ渡る。
 */
class AiUsageLimitGatewayTest {

    private final List<AuditLog> audits = new ArrayList<>();

    /** usageを返し、受け取った出力上限を記録するstub provider。 */
    private static class UsageProvider implements AiTextService {
        final List<Integer> maxOutputTokens = new ArrayList<>();

        @Override
        public String providerId() {
            return "gemini";
        }

        @Override
        public String generate(String prompt) {
            return generateWithUsage(prompt, 0).text();
        }

        @Override
        public AiGenerationResult generateWithUsage(String prompt, int maxOutputTokens) {
            this.maxOutputTokens.add(maxOutputTokens);
            return new AiGenerationResult("ok",
                    new CopilotProviderUsage(120, 30, 150, null, null));
        }
    }

    @Test
    void 監査にtoken数が残り用途別上限が渡る() {
        AiConfig config = config();
        UsageProvider provider = new UsageProvider();
        AiExecutionGateway gateway = gateway(config, provider, List.of());

        AiGatewayResult result = execute(gateway, AiGatewayRequest.USE_MATCHING);

        assertEquals(150, result.getProviderUsage().totalTokenCount());
        assertEquals(List.of(2048), provider.maxOutputTokens, "マッチングは2048（thinking分込み）");
        assertEquals(2, audits.size());
        AuditLog resultAudit = audits.get(1);
        assertEquals(AiExternalSendAuditor.APPLICATION_RESULT, resultAudit.getApplicationCode());
        assertTrue(resultAudit.getAfterState().contains("inTok=120"), resultAudit.getAfterState());
        assertTrue(resultAudit.getAfterState().contains("outTok=30"), resultAudit.getAfterState());
        assertTrue(resultAudit.getAfterState().contains("totTok=150"), resultAudit.getAfterState());
        assertTrue(resultAudit.getAfterState().contains("yenState=MEASURED"), resultAudit.getAfterState());
    }

    @Test
    void 上限超過は外部へ送らず429で監査に理由が残る() {
        AiConfig config = config();
        config.getUsageLimit().setTenantDailyTokens(1_000);
        UsageProvider provider = new UsageProvider();
        AuditLog past = new AuditLog();
        past.setApplicationCode(AiExternalSendAuditor.APPLICATION_RESULT);
        past.setUri("ai-external-send://host/MATCHING?provider=gemini&tenant=tenant-e1&le=77");
        past.setBeforeState("decision=ordinary-external-send;digest=-;purpose=MATCHING;model=m");
        past.setAfterState("outcome=RESPONSE_RECEIVED;reason=SUCCEEDED;bytes=100;inTok=900;outTok=90;"
                + "thinkTok=-;totTok=990;yen=-;yenState=MEASURED;ms=10");
        past.setCreatedAt(LocalDateTime.of(2026, 3, 1, 10, 0));
        AiExecutionGateway gateway = gateway(config, provider, List.of(past));

        BusinessException ex = assertThrows(BusinessException.class,
                () -> execute(gateway, AiGatewayRequest.USE_MATCHING));

        assertEquals(429, ex.getCode());
        assertEquals("error.ai.usageLimitExceeded", ex.getMessageKey());
        assertTrue(provider.maxOutputTokens.isEmpty(), "外部へ送らない");
        assertEquals(1, audits.size());
        AuditLog denied = audits.get(0);
        assertEquals(AiExternalSendAuditor.APPLICATION_DENIED, denied.getApplicationCode());
        assertEquals(429, denied.getStatus());
        assertTrue(denied.getAfterState().contains(
                "reason=" + AiOrdinaryUsageLimitGuard.REASON_TENANT_DAILY), denied.getAfterState());
        assertEquals(AiOrdinaryUsageLimitGuard.REASON_TENANT_DAILY, denied.getErrorCode());
    }

    private AiGatewayResult execute(AiExecutionGateway gateway, String useCase) {
        CopilotExecutionContext context = context();
        AiGatewayRequest request = AiGatewayRequest.builder()
                .useCase(useCase)
                .trustedInstruction("指示")
                .untrustedSourceText("原文サンプル")
                .persistRun(false)
                .requireJson(false)
                .executionContext(context).scopeContext(context.scope())
                .scopeHash(context.scopeHash()).resourceBearing(true)
                .build();
        return AccountingTenantContextHolder.runWithTenant("tenant-e1", () -> gateway.execute(request));
    }

    private AiExecutionGateway gateway(AiConfig config, AiTextService provider, List<AuditLog> pastRows) {
        AuditLogService auditLogService = mock(AuditLogService.class);
        doAnswer(invocation -> {
            audits.add(invocation.getArgument(0));
            return null;
        }).when(auditLogService).recordDomainEventRequired(any());
        Clock clock = Clock.fixed(Instant.parse("2026-03-01T01:00:00Z"), ZoneId.of("Asia/Tokyo"));
        AiExecutionGatewayImpl gateway = new AiExecutionGatewayImpl(provider, config,
                mock(AiOutboundProbe.class), new ObjectMapper(), mock(AiArtifactVersionMapper.class),
                mock(AiRecommendationRunMapper.class), mock(PlatformTransactionManager.class),
                clock, new AiProductionApprovalGate(config), new CopilotFeatureGate(config),
                new AiExternalSendAuditor(auditLogService));
        AuditLogMapper auditLogMapper = mock(AuditLogMapper.class);
        when(auditLogMapper.selectOrdinaryAiExternalSendForLimits(any(), any(), any(), any(), any())).thenReturn(pastRows);
        gateway.setOrdinaryUsageLimitGuard(new AiOrdinaryUsageLimitGuard(config, auditLogMapper, clock));
        return gateway;
    }

    private static AiConfig config() {
        AiConfig config = new AiConfig();
        config.setEnabled(true);
        config.setProvider("gemini");
        config.setApiKey("test-secret-key");
        config.setModel("some-model");
        config.setApiUrl("https://generativelanguage.googleapis.com/v1beta/models");
        config.getOrdinaryExternalSend().setEnabled(true);
        config.getOrdinaryExternalSend().setMatching(true);
        config.getOrdinaryExternalSend().setChat(true);
        return config;
    }

    private static CopilotExecutionContext context() {
        CopilotExecutionContext context = new CopilotExecutionContext("tenant-e1", 77L,
                Instant.parse("2026-03-01T00:00:00Z"), ZoneId.of("UTC"));
        EffectiveScopeSnapshot snapshot = new EffectiveScopeSnapshot(
                "tenant-e1", 77L, java.time.LocalDate.of(2026, 3, 1), "COMPANY_WIDE",
                true, false, false, null, null, null, null, null, null, null, null, null,
                EffectiveScopeSnapshotFactory.POLICY_VERSION, false, "ALL",
                "f3dd98b76990431a216c9bd8fcc7ccdefe410b23d53b81a26c02639edd0a498e");
        context.bindSnapshot(snapshot);
        context.bind("legacy.ai", CopilotQueryParameters.ofQuery("legacy.ai"), snapshot.scope());
        return context;
    }
}
