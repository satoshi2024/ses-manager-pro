package com.ses.controller.api;

import com.ses.dto.attendance.sync.AttendanceSyncResultDto;
import com.ses.dto.attendance.sync.AttendanceSyncRunDto;
import com.ses.entity.Menu;
import com.ses.service.MenuCacheService;
import com.ses.service.attendance.AttendanceSyncService;
import com.ses.service.security.AuthorizationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** T072 B1: 外部同期APIのロール・CSRF・scopeを確認するL2対象限定test。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AttendanceSyncApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private AttendanceSyncService attendanceSyncService;

    @MockitoBean
    private AuthorizationService authorizationService;

    @MockitoBean
    private MenuCacheService menuCacheService;

    @BeforeEach
    void setUp() {
        when(authorizationService.isAllowed(any(), anyString())).thenReturn(true);
        when(menuCacheService.getAllMenus()).thenReturn(java.util.List.of(
                Menu.builder().menuKey("work-record").pathPrefix("/work-record").apiPrefix("/api/work-records").build()));
        when(menuCacheService.getMenuKeysByRole("管理者")).thenReturn(java.util.List.of("work-record"));
        when(menuCacheService.getMenuKeysByRole("HR")).thenReturn(java.util.List.of("work-record"));
        when(menuCacheService.getMenuKeysByRole("マネージャー")).thenReturn(java.util.List.of("work-record"));
        when(attendanceSyncService.providerSource()).thenReturn("mock");
        when(attendanceSyncService.providerAvailable()).thenReturn(true);
        when(attendanceSyncService.lastResult()).thenReturn(AttendanceSyncResultDto.empty());
    }

    @Test
    @WithMockUser(roles = "営業")
    void 営業は同期APIへ到達できない() throws Exception {
        mockMvc.perform(post("/api/work-records/attendance/sync/run")
                        .param("month", "2026-08").param("direction", "push").with(csrf()))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/work-records/attendance/sync/status"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/work-records/attendance/sync/export-csv").param("month", "2026-08"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "要員")
    void 要員は同期APIへ到達できない() throws Exception {
        mockMvc.perform(post("/api/work-records/attendance/sync/run")
                        .param("month", "2026-08").with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャーはstatus閲覧はできるが_runは拒否される() throws Exception {
        mockMvc.perform(post("/api/work-records/attendance/sync/run")
                        .param("month", "2026-08").param("direction", "push").with(csrf()))
                .andExpect(status().isForbidden());
        verify(attendanceSyncService, never()).enqueue(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyBoolean());

        mockMvc.perform(get("/api/work-records/attendance/sync/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 管理者はrunを受け付けてすぐ返る_1715() throws Exception {
        // #1715: 画面のリクエストの中で全員分を送らず、受付（裏ジョブ登録）だけをして返る
        AttendanceSyncRunDto run = AttendanceSyncRunDto.builder()
                .runId(1L).workMonth("2026-08").direction("push").status("PENDING")
                .totalCount(100).doneCount(0).successCount(0).failedCount(0).build();
        when(attendanceSyncService.enqueue("2026-08", "push", false))
                .thenReturn(java.util.List.of(run));

        mockMvc.perform(post("/api/work-records/attendance/sync/run")
                        .param("month", "2026-08").param("direction", "push").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data[0].status").value("PENDING"))
                .andExpect(jsonPath("$.data[0].totalCount").value(100));
        verify(attendanceSyncService).enqueue("2026-08", "push", false);
        verify(attendanceSyncService, never()).syncPush(anyString());
    }

    @Test
    @WithMockUser(roles = "管理者")
    void runは不正なdirectionを400で拒否する() throws Exception {
        mockMvc.perform(post("/api/work-records/attendance/sync/run")
                        .param("month", "2026-08").param("direction", "bogus").with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
        verify(attendanceSyncService, never()).enqueue(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    @WithMockUser(roles = "管理者")
    void runはCSRFなしで403になる() throws Exception {
        mockMvc.perform(post("/api/work-records/attendance/sync/run")
                        .param("month", "2026-08").param("direction", "push"))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "HR")
    void HRはrunとCSV出力ができる() throws Exception {
        when(attendanceSyncService.enqueue("2026-08", "all", false)).thenReturn(java.util.List.of());
        mockMvc.perform(post("/api/work-records/attendance/sync/run")
                        .param("month", "2026-08").param("direction", "all").with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        verify(attendanceSyncService).enqueue("2026-08", "all", false);

        mockMvc.perform(get("/api/work-records/attendance/sync/export-csv").param("month", "2026-08"))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers
                        .header().string("Content-Disposition", org.hamcrest.Matchers.containsString("filename*=UTF-8''")));
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャーは人ごと結果と進み具合を見られるが_再送受付は拒否される() throws Exception {
        when(attendanceSyncService.persons("2026-08", "push")).thenReturn(java.util.List.of());
        when(attendanceSyncService.latestRuns("2026-08")).thenReturn(java.util.List.of());
        mockMvc.perform(get("/api/work-records/attendance/sync/persons")
                        .param("month", "2026-08").param("direction", "push"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/api/work-records/attendance/sync/runs").param("month", "2026-08"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(post("/api/work-records/attendance/sync/retry-failed")
                        .param("month", "2026-08").param("direction", "push").with(csrf()))
                .andExpect(status().isForbidden());
        verify(attendanceSyncService, never()).enqueue(anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyBoolean());
    }
}
