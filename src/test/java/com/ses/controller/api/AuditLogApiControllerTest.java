package com.ses.controller.api;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.ses.entity.AuditLog;
import com.ses.service.AuditLogService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 監査ログAPIのテスト（P8フォローアップ・提案11）。
 */
@WebMvcTest(AuditLogApiController.class)
class AuditLogApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AuditLogService auditLogService;

    @Test
    @WithMockUser(roles = "管理者")
    void page_管理者は200() throws Exception {
        when(auditLogService.page(any(Long.class), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class))).thenReturn(new Page<>());
        mockMvc.perform(get("/api/audit-logs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void page_AUTHで絞り込める() throws Exception {
        // #261: ログイン記録（AUTH）だけを絞り込める
        when(auditLogService.page(any(Long.class), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class))).thenReturn(new Page<>());
        mockMvc.perform(get("/api/audit-logs").param("method", "AUTH"))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(auditLogService).page(org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq(10L), org.mockito.ArgumentMatchers.argThat(c -> c != null && "AUTH".equals(c.method())));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void page_主体チャネルが空の旧行はLEGACY_UNRESOLVEDで返す() throws Exception {
        AuditLog legacy = new AuditLog();
        legacy.setMethod("POST");
        legacy.setUri("/api/legacy");
        legacy.setStatus(200);
        Page<AuditLog> page = new Page<>(1, 10, 1);
        page.setRecords(java.util.List.of(legacy));
        when(auditLogService.page(any(Long.class), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class))).thenReturn(page);

        mockMvc.perform(get("/api/audit-logs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].actorType").value("LEGACY_UNRESOLVED"))
                .andExpect(jsonPath("$.data.records[0].confirmationSource").value("LEGACY_UNRESOLVED"));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void page_未ログインの要求とログイン失敗は定時の処理と見分けられる_1896() throws Exception {
        Page<AuditLog> page = new Page<>(1, 10, 6);
        page.setRecords(java.util.List.of(
                systemRow("POST", null, 401, null),
                systemRow("PUT", "anonymousUser", 401, null),
                systemRow("AUTH", "typed-name", 401, null),
                systemRow("PURGE", null, 200, null),
                systemRow("POST", null, 200, "EXTERNAL_ACCOUNT_REFERENCE"),
                systemRow("AUTH", "user", 200, null)));
        when(auditLogService.page(any(Long.class), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class))).thenReturn(page);

        org.springframework.test.web.servlet.ResultActions result = mockMvc.perform(get("/api/audit-logs")).andExpect(status().isOk());
        for (int i = 0; i < 3; i++) {
            result.andExpect(jsonPath("$.data.records[" + i + "].actorType").value("UNAUTHENTICATED"))
                    .andExpect(jsonPath("$.data.records[" + i + "].confirmationSource").value("MANUAL_API"));
        }
        for (int i = 3; i < 6; i++) {
            result.andExpect(jsonPath("$.data.records[" + i + "].actorType").value("SYSTEM"))
                    .andExpect(jsonPath("$.data.records[" + i + "].confirmationSource").value("SCHEDULER_POLL"));
        }
    }

    private static AuditLog systemRow(String method, String username, int status, String referenceType) {
        AuditLog log = new AuditLog();
        log.setMethod(method);
        log.setUsername(username);
        log.setUri("/api/x");
        log.setStatus(status);
        log.setReferenceType(referenceType);
        log.setActorType("SYSTEM");
        log.setConfirmationSource("SCHEDULER_POLL");
        return log;
    }

    @Test
    @WithMockUser(roles = "管理者")
    void export_1000件を超えてもキーセットで全件を重複なく出力する() throws Exception {
        // #259: 1000件ずつ取得して全2500件を出す。OFFSETではなくIDキーセットのため、
        // 出力中に新しい行（id=9999）が挿入されても既出行は重複せず、新行も混ざらない
        java.util.List<AuditLog> all = new java.util.ArrayList<>();
        for (long id = 2500; id >= 1; id--) {
            AuditLog log = new AuditLog();
            log.setId(id);
            log.setUsername("user-" + id);
            log.setMethod("POST");
            log.setUri("/api/test");
            log.setStatus(200);
            all.add(log);
        }
        java.util.List<Long> requestedLastIds = new java.util.ArrayList<>();
        java.util.concurrent.atomic.AtomicBoolean inserted = new java.util.concurrent.atomic.AtomicBoolean();
        when(auditLogService.exportAfter(any(), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class)))
                .thenAnswer(invocation -> {
                    Long lastId = invocation.getArgument(0);
                    long size = invocation.getArgument(1);
                    org.junit.jupiter.api.Assertions.assertEquals(1000L, size,
                            "上限を超える件数を1回で求めない");
                    requestedLastIds.add(lastId);
                    if (lastId != null && inserted.compareAndSet(false, true)) {
                        AuditLog fresh = new AuditLog();
                        fresh.setId(9999L);
                        fresh.setUsername("user-9999");
                        fresh.setMethod("POST");
                        fresh.setUri("/api/test");
                        fresh.setStatus(200);
                        all.add(0, fresh);
                    }
                    return all.stream()
                            .filter(log -> lastId == null || log.getId() < lastId)
                            .limit(size)
                            .toList();
                });

        String csv = mockMvc.perform(get("/api/audit-logs/export.csv"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        java.util.List<String> lines = csv.lines().filter(line -> !line.isBlank()).toList();
        org.junit.jupiter.api.Assertions.assertEquals(2501, lines.size(), "見出し+全2500件");
        java.util.Set<String> usernames = new java.util.HashSet<>();
        lines.stream().skip(1).forEach(line -> usernames.add(line.split(",", -1)[1]));
        org.junit.jupiter.api.Assertions.assertEquals(2500, usernames.size(), "重複なし");
        org.junit.jupiter.api.Assertions.assertTrue(usernames.contains("user-2500"), "最も新しい行を含む");
        org.junit.jupiter.api.Assertions.assertTrue(usernames.contains("user-1"), "最も古い行まで含む");
        org.junit.jupiter.api.Assertions.assertFalse(usernames.contains("user-9999"),
                "出力中に挿入された行は混ざらない");
        org.junit.jupiter.api.Assertions.assertEquals(
                java.util.Arrays.asList(null, 1501L, 501L), requestedLastIds, "lastIdを進めながら取得する");
        org.mockito.Mockito.verify(auditLogService, org.mockito.Mockito.never())
                .page(any(Long.class), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void export_usernameとmethodの条件をキーセット取得へ渡す() throws Exception {
        AuditLog log = new AuditLog();
        log.setId(10L);
        log.setUsername("alice");
        log.setMethod("AUTH");
        log.setUri("/login");
        log.setStatus(200);
        when(auditLogService.exportAfter(any(), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class)))
                .thenReturn(java.util.List.of(log));

        mockMvc.perform(get("/api/audit-logs/export.csv").param("username", "ali").param("method", "AUTH"))
                .andExpect(status().isOk());

        org.mockito.Mockito.verify(auditLogService).exportAfter(org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.eq(1000L), org.mockito.ArgumentMatchers.argThat(c -> c != null && "ali".equals(c.username()) && "AUTH".equals(c.method())));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void export_同時実行上限を超えたらCSVヘッダを書く前に429() throws Exception {
        com.ses.service.export.ExportConcurrencyLimiter.configure(2);
        com.ses.service.export.ExportConcurrencyLimiter.acquire();
        com.ses.service.export.ExportConcurrencyLimiter.acquire();
        try {
            mockMvc.perform(get("/api/audit-logs/export.csv"))
                    .andExpect(status().isTooManyRequests())
                    .andExpect(jsonPath("$.code").value(429))
                    .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.header()
                            .doesNotExist(org.springframework.http.HttpHeaders.CONTENT_DISPOSITION));
            org.mockito.Mockito.verify(auditLogService, org.mockito.Mockito.never())
                    .exportAfter(any(), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class));
        } finally {
            com.ses.service.export.ExportConcurrencyLimiter.release();
            com.ses.service.export.ExportConcurrencyLimiter.release();
        }
    }

    @Test
    @WithMockUser(roles = "管理者")
    void export_主体チャネルと相関属性をCSVへ出力する() throws Exception {
        AuditLog providerCallback = new AuditLog();
        providerCallback.setId(7L);
        providerCallback.setMethod("POST");
        providerCallback.setUri("/api/external-accounts/7/confirm-revoke");
        providerCallback.setStatus(200);
        providerCallback.setActorType("PROVIDER");
        providerCallback.setConfirmationSource("PROVIDER_CALLBACK");
        providerCallback.setReferenceType("EXTERNAL_ACCOUNT_REFERENCE");
        providerCallback.setReferenceId(7L);
        providerCallback.setCorrelationId("callback-correlation");
        providerCallback.setIdempotencyKey("provider-event-7");
        when(auditLogService.exportAfter(any(), any(Long.class), any(com.ses.dto.audit.AuditLogSearchCriteria.class)))
                .thenReturn(java.util.List.of(providerCallback));

        mockMvc.perform(get("/api/audit-logs/export.csv"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.containsString("PROVIDER_CALLBACK"),
                                org.hamcrest.Matchers.containsString("callback-correlation"),
                                org.hamcrest.Matchers.containsString("provider-event-7"))));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void page_期間URI対象結果の条件を渡す_1174() throws Exception {
        when(auditLogService.page(any(Long.class), any(Long.class),
                any(com.ses.dto.audit.AuditLogSearchCriteria.class))).thenReturn(new Page<>());
        mockMvc.perform(get("/api/audit-logs")
                        .param("fromDate", "2026-12-01").param("toDate", "2026-12-23")
                        .param("uriKeyword", "/api/contracts")
                        .param("referenceType", "CONTRACT").param("referenceId", "42")
                        .param("result", "FAILURE"))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(auditLogService).page(
                org.mockito.ArgumentMatchers.eq(1L), org.mockito.ArgumentMatchers.eq(10L),
                org.mockito.ArgumentMatchers.argThat(c -> c != null
                        && java.time.LocalDateTime.of(2026, 12, 1, 0, 0).equals(c.from())
                        // 終了日は終日含むため翌日0時未満
                        && java.time.LocalDateTime.of(2026, 12, 24, 0, 0).equals(c.toExclusive())
                        && "/api/contracts".equals(c.uriKeyword())
                        && "CONTRACT".equals(c.referenceType())
                        && Long.valueOf(42L).equals(c.referenceId())
                        && "FAILURE".equals(c.result())));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void page_期間が逆転していたら400_1174() throws Exception {
        mockMvc.perform(get("/api/audit-logs")
                        .param("fromDate", "2026-12-23").param("toDate", "2026-12-01"))
                .andExpect(status().isBadRequest());
    }
}
