package com.ses.service.ai;

import com.ses.config.AiConfig;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.service.EngineerService;
import com.ses.service.ProjectService;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import com.ses.service.ai.copilot.CopilotExecutionContextFactory;
import com.ses.service.ai.copilot.CopilotFeatureGate;
import com.ses.service.security.DataScopeService;
import com.ses.service.security.OrganizationScopeService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

import com.ses.common.exception.BusinessException;

/** NF08: legacy入口的認可日付が固定ClockのLocalDateではなくcontext.asOf/zoneに束縛される。 */
@ExtendWith(MockitoExtension.class)
class LegacyAiEndpointBoundaryContextTest {
    @Mock EngineerService engineerService;
    @Mock ProjectService projectService;
    @Mock DataScopeService dataScopeService;
    @Mock OrganizationScopeService organizationScopeService;
    @Mock CopilotExecutionContextFactory contextFactory;
    @Mock LegacyAiExecutionContextBinder contextBinder;

    @Test
    void UTCとLosAngelesの日付境界を同じcanonical判定へ渡す() {
        Engineer engineer = engineer(1L, 77L);
        when(engineerService.getById(1L)).thenReturn(engineer);
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedEngineerIds(LocalDate.of(2026, 3, 1))).thenReturn(Set.of(1L));
        when(dataScopeService.allowedEngineerIds(LocalDate.of(2026, 2, 28))).thenReturn(Set.of());
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        when(contextBinder.bind(any())).thenAnswer(invocation -> invocation.getArgument(0));
        LegacyAiEndpointBoundary boundary = boundary();

        CopilotExecutionContext utc = context("2026-03-01T00:00:00Z", "UTC");
        when(contextFactory.createForLegacyAi(org.mockito.ArgumentMatchers.any())).thenReturn(utc);
        assertEquals(engineer, boundary.assertEngineer(1L));

        CopilotExecutionContext losAngeles = context("2026-03-01T07:59:59Z", "America/Los_Angeles");
        when(contextFactory.createForLegacyAi(org.mockito.ArgumentMatchers.any())).thenReturn(losAngeles);
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> boundary.assertEngineer(1L),
                "同じInstantでもtenant zoneの業務日付を使い、境界前のscopeを再利用しない");
    }

    @Test
    void legacyとcanonicalは同じcontextで法人とscopeを判定しcontext無しは拒否する() {
        Project project = new Project();
        project.setId(10L);
        project.setLegalEntityId(77L);
        when(projectService.getById(10L)).thenReturn(project);
        when(dataScopeService.isScoped()).thenReturn(true);
        when(dataScopeService.allowedProjectIds(any())).thenReturn(Set.of(10L));
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        LegacyAiEndpointBoundary boundary = boundary();
        CopilotExecutionContext context = context("2026-03-01T08:00:00Z", "America/Los_Angeles");
        AiMatchingScopeGuard canonical = new AiMatchingScopeGuard(dataScopeService, organizationScopeService,
                contextFactory, contextBinder);

        assertTrue(canonical.allowsProject(10L, context));
        assertEquals(project, boundary.assertProject(10L, context));
        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> boundary.assertProject(10L, null));
    }

    @Test
    void 法人がcanonicalcontextと違えばlegacyも拒否する() {
        Engineer engineer = engineer(1L, 88L);
        when(engineerService.getById(1L)).thenReturn(engineer);
        when(dataScopeService.isScoped()).thenReturn(false);
        when(organizationScopeService.hasFullAccess()).thenReturn(true);
        LegacyAiEndpointBoundary boundary = boundary();
        CopilotExecutionContext context = context("2026-03-01T00:00:00Z", "UTC");

        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> boundary.assertEngineer(1L, context));
    }

    @Test
    void legacy境界は固定ClockのnowではなくExecutionContext日付を使う() throws Exception {
        String source = Files.readString(Path.of("src/main/java/com/ses/service/ai/LegacyAiEndpointBoundary.java"),
                StandardCharsets.UTF_8);
        assertFalse(source.contains("LocalDate.now"));
        assertFalse(source.contains("Clock clock"));
        assertTrue(source.contains("context.asOfDate()"));
        assertTrue(source.contains("CopilotExecutionContextFactory"));
    }

    @Test
    void createContextはaiEnabledFalseで503になりscope判定へ進まない() {
        AiConfig config = new AiConfig();
        config.setEnabled(false);
        config.setProvider("mock");
        LegacyAiEndpointBoundary boundary = new LegacyAiEndpointBoundary(
                engineerService, projectService, dataScopeService, organizationScopeService,
                contextFactory, contextBinder, new CopilotFeatureGate(config));

        BusinessException ex = assertThrows(BusinessException.class, boundary::createContext);
        assertEquals(503, ex.getCode());
    }

    @Test
    void assertEndpointAllowedもaiEnabledFalseで503() {
        AiConfig config = new AiConfig();
        config.setEnabled(false);
        config.setProvider("mock");
        LegacyAiEndpointBoundary boundary = new LegacyAiEndpointBoundary(
                engineerService, projectService, dataScopeService, organizationScopeService,
                contextFactory, contextBinder, new CopilotFeatureGate(config));

        BusinessException ex = assertThrows(BusinessException.class, boundary::assertEndpointAllowed);
        assertEquals(503, ex.getCode());
    }

    @Test
    void 法人backfill未完了は404に隠蔽せず503で返す() {
        // #836/#1184 factory のシステム側503をboundaryが404に隠蔽しないことを固定する。
        // （法人未設定行そのものはlegacy入口では候補から外れるだけで503にしない。）
        when(contextFactory.createForLegacyAi(org.mockito.ArgumentMatchers.any())).thenThrow(
                BusinessException.of(503, "error.legalEntity.backfillIncomplete"));
        BusinessException ex = assertThrows(BusinessException.class, boundary()::createContext);
        assertEquals(503, ex.getCode());
        assertEquals("error.legalEntity.backfillIncomplete", ex.getMessageKey());
    }

    @Test
    void 法人backfill未完了の案内文言は4言語にある() throws Exception {
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String text = Files.readString(
                    Path.of("src/main/resources", bundle), StandardCharsets.UTF_8);
            assertTrue(text.contains("error.legalEntity.backfillIncomplete="), bundle);
            assertTrue(text.contains("error.legalEntity.readinessUnavailable="), bundle);
        }
        String zh = Files.readString(Path.of("src/main/resources/messages_zh_CN.properties"),
                StandardCharsets.UTF_8);
        for (String line : zh.split("\\R")) {
            if (line.startsWith("error.legalEntity.")) {
                assertFalse(line.contains("要员"), line);
                assertFalse(line.contains("・"), line);
            }
        }
    }

    @Test
    void システム側503はそのまま返しscope403だけ404に寄せる() {
        when(contextFactory.createForLegacyAi(org.mockito.ArgumentMatchers.any())).thenThrow(
                BusinessException.of(503, "error.legalEntity.readinessUnavailable"));
        BusinessException unavailable = assertThrows(BusinessException.class,
                boundary()::createContext);
        assertEquals(503, unavailable.getCode());
        assertEquals("error.legalEntity.readinessUnavailable", unavailable.getMessageKey());

        // 対象の存在を伏せるscope・法人contextの403は従来どおり404。
        org.mockito.Mockito.doThrow(BusinessException.of(403, "LEGAL_ENTITY_CONTEXT_REQUIRED"))
                .when(contextFactory).createForLegacyAi(org.mockito.ArgumentMatchers.any());
        BusinessException denied = assertThrows(BusinessException.class,
                boundary()::createContext);
        assertEquals(404, denied.getCode());
        assertEquals("error.scope.notFound", denied.getMessageKey());

        // 法人が1つも割り当てられていない設定漏れは、対象の有無と関係がないため理由を返す。
        org.mockito.Mockito.doThrow(BusinessException.of(403, "error.legalEntity.notAssigned"))
                .when(contextFactory).createForLegacyAi(org.mockito.ArgumentMatchers.any());
        BusinessException notAssigned = assertThrows(BusinessException.class,
                boundary()::createContext);
        assertEquals(403, notAssigned.getCode());
        assertEquals("error.legalEntity.notAssigned", notAssigned.getMessageKey());
    }

    private LegacyAiEndpointBoundary boundary() {
        AiConfig config = new AiConfig();
        config.setEnabled(true);
        config.setProvider("mock");
        config.setExternalSendEnabled(false);
        return new LegacyAiEndpointBoundary(engineerService, projectService, dataScopeService,
                organizationScopeService, contextFactory, contextBinder,
                new CopilotFeatureGate(config));
    }

    private static CopilotExecutionContext context(String instant, String zone) {
        return new CopilotExecutionContext("tenant-e1", 77L, Instant.parse(instant), ZoneId.of(zone));
    }

    private static Engineer engineer(Long id, Long legalEntityId) {
        Engineer engineer = new Engineer();
        engineer.setId(id);
        engineer.setLegalEntityId(legalEntityId);
        return engineer;
    }
}
