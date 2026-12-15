package com.ses.controller.api;

import com.ses.service.security.ActionPermissionResolver;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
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
 * ENT-BREAKGLASS-UI B1・B2: 緊急の手続の一覧・起票・承認・終了と、緊急の口座の登録し直しの API は管理者だけ。{@code /api/security/break-glass}
 * の下は全て {@code break-glass.manage} に解決し（未登録の root で管理者まで 403 にならない）、管理者以外は role の短絡も group も無く拒まれる。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class BreakGlassApiSecurityTest {

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    /** 変更の要求（builder は with で変わるため、毎回作る）。 */
    private static List<MockHttpServletRequestBuilder> writes() {
        return List.of(post("/api/security/break-glass/incidents"), post("/api/security/break-glass/incidents/1/approve"),
                post("/api/security/break-glass/incidents/1/close"), post("/api/security/break-glass/account-resets"),
                post("/api/security/break-glass/account-resets/1/approve"));
    }

    @Test
    void 管理者以外は一覧も起票も承認も終了も登録し直しも403で未認証は401() throws Exception {
        for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
            for (String path : List.of("/api/security/break-glass/incidents", "/api/security/break-glass/account-resets/targets")) {
                mockMvc.perform(get(path).with(as(role))).andExpect(status().isForbidden());
            }
            for (MockHttpServletRequestBuilder write : writes()) {
                mockMvc.perform(write.with(as(role)).with(csrf()).contentType(MediaType.APPLICATION_JSON).content("{}"))
                        .andExpect(status().isForbidden());
            }
        }
        mockMvc.perform(get("/api/security/break-glass/incidents")).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/security/break-glass/account-resets/targets")).andExpect(status().isUnauthorized());
    }

    @Test
    void break_glassの下は全てbreak_glass_manageに解決しどのgroupにもseedしない() {
        for (String uri : List.of("/api/security/break-glass/incidents", "/api/security/break-glass/incidents/3/close",
                "/api/security/break-glass/account-resets", "/api/security/break-glass/account-resets/targets",
                "/api/security/break-glass/account-resets/3/approve")) {
            assertThat(ActionPermissionResolver.resolve("GET", uri)).as(uri).isEqualTo("break-glass.manage");
            assertThat(ActionPermissionResolver.resolve("POST", uri)).as(uri).isEqualTo("break-glass.manage");
        }
        assertThat(ActionPermissionResolver.isKnownAction("break-glass.manage"))
                .as("既知の resource でない（group の無い利用者の legacy と、緊急の手続の許可の一覧に入らない）").isFalse();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_permission_group_action WHERE action_key LIKE 'break-glass%' "
                + "AND deleted_flag = 0", Integer.class)).as("どの group にも seed しない（role ごとの判定は ActionPermissionMatrixTest）")
                .isZero();
    }

    @Test
    void 管理者は一覧と対象を読めてCSRFの無い変更は拒まれ登録し直しは緊急の口座でない対象を拒む() throws Exception {
        jdbc.update("DELETE FROM t_break_glass_incident");
        mockMvc.perform(get("/api/security/break-glass/incidents").with(as("管理者")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.total").value(0));
        mockMvc.perform(get("/api/security/break-glass/account-resets/targets").with(as("管理者")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.available").value(true))
                .andExpect(jsonPath("$.data.accounts.length()").value(0));
        for (MockHttpServletRequestBuilder write : writes()) {
            mockMvc.perform(write.with(as("管理者")).contentType(MediaType.APPLICATION_JSON).content("{}"))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(post("/api/security/break-glass/account-resets").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetUserId\":1,\"reason\":\"端末の紛失\",\"correlationId\":\"CHG-1\"}"))
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("この利用者は、登録し直せる緊急のアカウントではありません"));
        mockMvc.perform(post("/api/security/break-glass/account-resets/999999/approve").with(as("管理者")).with(csrf()))
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("この登録し直しの申請は承認できません（取り下げ済み・期限切れ・承認済みなど）"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_break_glass_incident", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_activation WHERE purpose = 'BREAK_GLASS_RESET'",
                Integer.class)).as("承認の前は設定コードを出さない").isZero();
    }

    @Test
    void 一般の設定コードの発行では緊急の口座用の目的を出せない() throws Exception {
        jdbc.update("INSERT INTO sys_user (username, password, real_name, role, status, tenant_id) "
                + "VALUES ('bgui-sales', 'x', '営業 一郎', '営業', 1, 'default')");
        Long sales = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = 'bgui-sales'", Long.class);
        mockMvc.perform(post("/api/users/" + sales + "/security/activation").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"purpose\":\"BREAK_GLASS_RESET\",\"reason\":\"試験\"}"))
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("緊急のアカウントの設定コードは、登録し直しの申請と別の管理者の承認の後にだけ発行します"));
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM t_user_activation WHERE purpose = 'BREAK_GLASS_RESET'",
                Integer.class)).isZero();
    }

    @Test
    void 利用者の画面は管理者に緊急の手続のtabを出し文言をkeyのまま出さない() throws Exception {
        String html = mockMvc.perform(get("/user/list").with(as("管理者")))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(html).contains("id=\"break-glass-tab\"", "id=\"break-glass-pane\"", "id=\"breakGlassIncidentModal\"",
                "/js/modules/user-break-glass.js", "id=\"break-glass-reset-form\"", "id=\"mfa-reset-available\"",
                "id=\"user-delete-available\"", "緊急の手続", "許可した操作");
        Matcher raw = Pattern.compile("breakGlass\\.[A-Za-z0-9_.]+").matcher(html);
        assertThat(raw.find() ? raw.group() : null).as("message key がそのまま出ている").isNull();
    }

    private static RequestPostProcessor as(String role) {
        return SecurityMockMvcRequestPostProcessors.authentication(
                TenantTestSecurity.authentication(1L, "bgui-" + role, "default", role));
    }
}
