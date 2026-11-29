package com.ses.controller.api;

import com.ses.service.security.ActionPermissionResolver;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-UI-A 4: 隔離中のファイルの API と画面は管理者だけ。CSRF の無い要求を拒み、保存名を返さず、画面は文言を key のまま出さない。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class FileQuarantineApiSecurityTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 管理者以外は画面もAPIも403になり未認証は401になる() throws Exception {
        for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
            for (String path : List.of("/api/file-quarantine", "/api/file-quarantine/summary",
                    "/api/file-quarantine/targets", "/file-quarantine")) {
                mockMvc.perform(get(path).with(as(role))).andExpect(status().isForbidden());
            }
            mockMvc.perform(post("/api/file-quarantine/rescan").with(as(role)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[1]}"))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/file-quarantine")).andExpect(status().isUnauthorized());
    }

    @Test
    void 管理者は一覧と再検査を使え保存名は返らずCSRFが要る() throws Exception {
        jdbc.update("DELETE FROM t_file_security_metadata");
        jdbc.update("INSERT INTO t_file_security_metadata (tenant_id, stored_name, file_kind, storage_state, scan_status, "
                + "rejection_reason, created_at, deleted_flag) VALUES ('default', 'secretstoredname.pdf', 'SKILL_SHEET', "
                + "'QUARANTINED', 'UNAVAILABLE', 'scanner failed', TIMESTAMP '2026-01-01 00:00:00', 0)");

        String json = mockMvc.perform(get("/api/file-quarantine").with(as("管理者")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.records[0].fileKind").value("SKILL_SHEET"))
                .andExpect(jsonPath("$.data.records[0].status").value("UNAVAILABLE"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(json).doesNotContain("secretstoredname").doesNotContain("scanner failed");
        mockMvc.perform(get("/api/file-quarantine/summary").with(as("管理者")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.rescannable").value(1));
        mockMvc.perform(get("/api/file-quarantine/targets").with(as("管理者")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.ids.length()").value(1));
        mockMvc.perform(post("/api/file-quarantine/rescan").with(as("管理者"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[1]}"))
                .andExpect(status().isForbidden());
        mockMvc.perform(post("/api/file-quarantine/rescan").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("再検査するファイルを選んでください"));
        mockMvc.perform(post("/api/file-quarantine/rescan").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ids\":[1,2,3,4,5,6,7,8,9,10,11]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("一度に再検査できるのは 10 件までです"));
    }

    @Test
    void menuは管理者だけに付きapi_prefixはactionに解決できる() {
        assertThat(jdbc.queryForList("SELECT r.role FROM t_role_menu r JOIN m_menu m ON m.id = r.menu_id "
                + "WHERE m.menu_key = 'file-quarantine'", String.class)).containsExactly("管理者");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM m_menu WHERE sort_order = 265 "
                + "AND menu_key <> 'file-quarantine'", Integer.class)).isZero();
        assertThat(ActionPermissionResolver.resolve("GET", jdbc.queryForObject(
                "SELECT api_prefix FROM m_menu WHERE menu_key = 'file-quarantine'", String.class)))
                .isEqualTo("file-quarantine.view");
    }

    @Test
    void 画面は管理者にmenuを出し文言をkeyのまま出さない() throws Exception {
        String html = mockMvc.perform(get("/file-quarantine").with(as("管理者")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("href=\"/file-quarantine\"", "id=\"rescanAll\"", "id=\"rescanSelected\"",
                "/js/modules/file-quarantine.js", "隔離中のファイル", "id=\"rescanProgress\"");
        assertThat(html).containsPattern(
                "(?s)<div class=\"card bg-card border-dark shadow-sm mb-3\">\\s*<div class=\"card-body\">\\s*<form id=\"searchForm\"");
        Matcher raw = Pattern.compile("fileQuarantine\\.[A-Za-z0-9_.]+").matcher(html);
        assertThat(raw.find() ? raw.group() : null).as("message key がそのまま出ている").isNull();
        assertThat(html).doesNotContain("<datalist").doesNotContain("PRIVACY_EXPORT").doesNotContain("FEATURE_SIGN_OFF");
        assertThat(mockMvc.perform(get("/dashboard").with(as("HR"))).andReturn().getResponse()
                .getContentAsString(StandardCharsets.UTF_8)).doesNotContain("href=\"/file-quarantine\"");
    }

    private static RequestPostProcessor as(String role) {
        return SecurityMockMvcRequestPostProcessors.authentication(
                TenantTestSecurity.authentication(1L, "entui-" + role, "default", role));
    }
}
