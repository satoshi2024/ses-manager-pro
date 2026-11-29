package com.ses.controller.api;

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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-UI-A 1: 全ての組織へ法人を割り当てる API は管理者だけが使え、CSRF の無い要求と範囲外の番号を拒む。組織の画面は管理者にだけ
 * 割当ての操作を出し、文言を key のまま出さない。会計連携の案内は企業が実行できる操作を指す。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class OrganizationLegalEntityApiSecurityTest {

    private static final String BODY =
            "{\"legalEntityId\":1,\"organizationCount\":999999,\"organizationChange\":0,\"costCenterChange\":0}";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;

    @Test
    void 管理者以外は候補も件数も割当ても403になる() throws Exception {
        for (String role : List.of("営業", "HR", "マネージャー", "要員")) {
            mockMvc.perform(get("/api/organizations/legal-entity/candidates").with(as(role)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get("/api/organizations/legal-entity/preview").param("legalEntityId", "1").with(as(role)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post("/api/organizations/legal-entity/assign").with(as(role)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isForbidden());
        }
        mockMvc.perform(get("/api/organizations/legal-entity/candidates")).andExpect(status().isUnauthorized());
    }

    @Test
    void 管理者は候補と件数を読めて件数の合わない割当ては409になる() throws Exception {
        mockMvc.perform(get("/api/organizations/legal-entity/candidates").with(as("管理者")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get("/api/organizations/legal-entity/preview").param("legalEntityId", "1").with(as("管理者")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.legalEntityId").value(1));
        mockMvc.perform(post("/api/organizations/legal-entity/assign").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("確認の後に組織または原価部門が変わりました。件数をもう一度確認してください"));
    }

    @Test
    void CSRFの無い割当てと範囲外の番号を拒む() throws Exception {
        mockMvc.perform(post("/api/organizations/legal-entity/assign").with(as("管理者"))
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        mockMvc.perform(get("/api/organizations/legal-entity/preview").param("legalEntityId", "0").with(as("管理者")))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/organizations/legal-entity/assign").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"legalEntityId\":1}"))
                .andExpect(status().isBadRequest());
        // 組織・原価部門の保存も、範囲外の番号を入力の誤りとして拒む
        mockMvc.perform(put("/api/organizations/1").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"legalEntityId\":-1,\"code\":\"X\",\"name\":\"x\",\"type\":\"部\","
                                + "\"validFrom\":\"2026-01-01\",\"version\":0}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/organizations/cost-centers").with(as("管理者")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"legalEntityId\":1000000000,\"code\":\"X\",\"name\":\"x\",\"validFrom\":\"2026-01-01\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 組織の画面は管理者にだけ割当ての操作を出し文言をkeyのまま出さない() throws Exception {
        String admin = page("管理者");
        assertThat(admin).contains("id=\"assignLegalEntityButton\"", "id=\"legalEntityAssignModal\"",
                "id=\"organizationLegalEntity\"", "id=\"costCenterLegalEntity\"",
                "data-legal-entity-editable=\"true\"", "全ての組織に法人を割り当てる");
        Matcher raw = Pattern.compile("organization\\.legalEntity[A-Za-z0-9_.]*").matcher(admin);
        assertThat(raw.find() ? raw.group() : null).as("message key がそのまま出ている").isNull();
        assertThat(admin).doesNotContain("<datalist");

        jdbc.update("INSERT INTO t_role_menu (role, menu_id) SELECT 'マネージャー', m.id FROM m_menu m "
                + "WHERE m.menu_key = 'organization' AND NOT EXISTS (SELECT 1 FROM t_role_menu r "
                + "WHERE r.role = 'マネージャー' AND r.menu_id = m.id)");
        String manager = page("マネージャー");
        assertThat(manager).contains("id=\"organizationLegalEntity\"", "data-legal-entity-editable=\"false\"")
                .doesNotContain("id=\"assignLegalEntityButton\"", "id=\"legalEntityAssignModal\"");
    }

    @Test
    void 会計連携の法人未設定の文言は内部の用語を出さず組織管理の画面を案内する() throws Exception {
        for (String bundle : List.of("messages.properties", "messages_en.properties", "messages_ko.properties",
                "messages_zh_CN.properties")) {
            java.util.Properties properties = new java.util.Properties();
            try (java.io.Reader reader = java.nio.file.Files.newBufferedReader(
                    java.nio.file.Path.of("src/main/resources", bundle), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            for (String key : List.of("error.accounting.legalEntityMissing", "accounting.preview.legalEntityMissing")) {
                assertThat(properties.getProperty(key)).as(bundle + " " + key).isNotBlank()
                        .doesNotContain("NF05").doesNotContainIgnoringCase("backfill");
            }
        }
    }

    private String page(String role) throws Exception {
        return mockMvc.perform(get("/organization/list").with(as(role)))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    private static RequestPostProcessor as(String role) {
        return SecurityMockMvcRequestPostProcessors.authentication(
                TenantTestSecurity.authentication(1L, "entui-" + role, "default", role));
    }
}
