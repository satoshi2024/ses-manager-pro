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
        when(auditLogService.page(any(Long.class), any(Long.class), any(), any())).thenReturn(new Page<>());
        mockMvc.perform(get("/api/audit-logs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void page_AUTHで絞り込める() throws Exception {
        // #261: ログイン記録（AUTH）だけを絞り込める
        when(auditLogService.page(any(Long.class), any(Long.class), any(), any())).thenReturn(new Page<>());
        mockMvc.perform(get("/api/audit-logs").param("method", "AUTH"))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(auditLogService).page(1L, 10L, null, "AUTH");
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
        when(auditLogService.page(any(Long.class), any(Long.class), any(), any())).thenReturn(page);

        mockMvc.perform(get("/api/audit-logs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.records[0].actorType").value("LEGACY_UNRESOLVED"))
                .andExpect(jsonPath("$.data.records[0].confirmationSource").value("LEGACY_UNRESOLVED"));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void export_1000件を超えても全件を出力する() throws Exception {
        // #259: ページ上限1000件で打ち切らず、1000件ずつ取得して全2500件を出す
        when(auditLogService.page(any(Long.class), any(Long.class), any(), any()))
                .thenAnswer(invocation -> {
                    long current = invocation.getArgument(0);
                    long size = invocation.getArgument(1);
                    org.junit.jupiter.api.Assertions.assertEquals(1000L, size,
                            "上限を超える件数を1回で求めない");
                    long total = 2500;
                    long from = (current - 1) * size;
                    long count = Math.max(0, Math.min(size, total - from));
                    Page<AuditLog> page = new Page<>(current, size, total);
                    java.util.List<AuditLog> records = new java.util.ArrayList<>();
                    for (long i = 0; i < count; i++) {
                        AuditLog log = new AuditLog();
                        log.setUsername("user-" + (from + i));
                        log.setMethod("POST");
                        log.setUri("/api/test");
                        log.setStatus(200);
                        records.add(log);
                    }
                    page.setRecords(records);
                    return page;
                });

        String csv = mockMvc.perform(get("/api/audit-logs/export.csv"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);

        long lines = csv.lines().filter(line -> !line.isBlank()).count();
        org.junit.jupiter.api.Assertions.assertEquals(2501, lines, "見出し+全2500件");
        org.junit.jupiter.api.Assertions.assertTrue(csv.contains("user-0"));
        org.junit.jupiter.api.Assertions.assertTrue(csv.contains("user-2499"), "最も古い行まで含む");
    }

    @Test
    @WithMockUser(roles = "管理者")
    void export_主体チャネルと相関属性をCSVへ出力する() throws Exception {
        AuditLog providerCallback = new AuditLog();
        providerCallback.setMethod("POST");
        providerCallback.setUri("/api/external-accounts/7/confirm-revoke");
        providerCallback.setStatus(200);
        providerCallback.setActorType("PROVIDER");
        providerCallback.setConfirmationSource("PROVIDER_CALLBACK");
        providerCallback.setReferenceType("EXTERNAL_ACCOUNT_REFERENCE");
        providerCallback.setReferenceId(7L);
        providerCallback.setCorrelationId("callback-correlation");
        providerCallback.setIdempotencyKey("provider-event-7");
        Page<AuditLog> page = new Page<>(1, 10000, 1);
        page.setRecords(java.util.List.of(providerCallback));
        when(auditLogService.page(any(Long.class), any(Long.class), any(), any())).thenReturn(page);

        mockMvc.perform(get("/api/audit-logs/export.csv"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content()
                        .string(org.hamcrest.Matchers.allOf(
                                org.hamcrest.Matchers.containsString("PROVIDER_CALLBACK"),
                                org.hamcrest.Matchers.containsString("callback-correlation"),
                                org.hamcrest.Matchers.containsString("provider-event-7"))));
    }
}
