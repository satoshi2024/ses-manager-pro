package com.ses.controller.api;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 派遣労働者の雇用条件API（#1021）:
 * 編集は管理者・HR、マネージャーは参照のみ、営業・要員は不可。
 * 適用期間の重なり400、BP要員の登録拒否、version競合409。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
@Sql(scripts = "/sql/engineer-schema-h2.sql")
class EngineerDispatchEmploymentApiTest {

    private static final String FIXED_TERM_BODY = "{"
            + "\"employmentTermType\":\"FIXED_TERM\","
            + "\"employmentStartDate\":\"2026-04-01\",\"employmentEndDate\":\"2027-03-31\","
            + "\"continuousEmploymentStartDate\":\"2025-04-01\","
            + "\"validFrom\":\"2026-04-01\",\"validTo\":\"2027-03-31\"}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @org.springframework.test.context.bean.override.mockito.MockitoBean
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.when(organizationScopeService.hasFullAccess()).thenReturn(true);
    }

    @Test
    @WithMockUser(roles = "HR")
    void HRは有期の雇用条件を登録変更削除できる() throws Exception {
        long engineerId = insertEngineer("契約社員");
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";

        String created = mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(FIXED_TERM_BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.employmentTermType").value("FIXED_TERM"))
                .andExpect(jsonPath("$.data.employmentEndDate").value("2027-03-31"))
                .andExpect(jsonPath("$.data.continuousEmploymentStartDate").value("2025-04-01"))
                .andExpect(jsonPath("$.data.version").value(0))
                .andReturn().getResponse().getContentAsString();
        long id = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("id").asLong();

        mockMvc.perform(get(base))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canEdit").value(true))
                .andExpect(jsonPath("$.data.employmentType").value("契約社員"))
                .andExpect(jsonPath("$.data.items.length()").value(1));

        // 無期へ変更（終了日は空にする）
        mockMvc.perform(put(base + "/" + id).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"INDEFINITE\","
                                + "\"employmentStartDate\":\"2026-04-01\","
                                + "\"validFrom\":\"2026-04-01\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.employmentTermType").value("INDEFINITE"))
                .andExpect(jsonPath("$.data.employmentEndDate").doesNotExist())
                .andExpect(jsonPath("$.data.version").value(1));

        // versionが無い・古い削除は409
        mockMvc.perform(delete(base + "/" + id).with(csrf()))
                .andExpect(status().isConflict());
        mockMvc.perform(delete(base + "/" + id).param("version", "0").with(csrf()))
                .andExpect(status().isConflict());
        mockMvc.perform(delete(base + "/" + id).param("version", "1").with(csrf()))
                .andExpect(status().isOk());
        mockMvc.perform(get(base))
                .andExpect(jsonPath("$.data.items.length()").value(0));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void 適用期間が重なる登録と変更は400で隣接する期間は登録できる() throws Exception {
        long engineerId = insertEngineer("正社員");
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";
        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(FIXED_TERM_BODY))
                .andExpect(status().isOk());

        // 期間の途中から始まる重なり
        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"INDEFINITE\","
                                + "\"employmentStartDate\":\"2027-01-01\",\"validFrom\":\"2027-01-01\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("重なっています")));

        // 終了日の翌日からは重ならない
        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"INDEFINITE\","
                                + "\"employmentStartDate\":\"2027-04-01\",\"validFrom\":\"2027-04-01\"}"))
                .andExpect(status().isOk());

        // 無期限の行がある状態では、それより後の登録も重なる
        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"INDEFINITE\","
                                + "\"employmentStartDate\":\"2028-04-01\",\"validFrom\":\"2028-04-01\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @WithMockUser(roles = "HR")
    void 有期で終了日なしと無期で終了日ありは項目名入りの400() throws Exception {
        long engineerId = insertEngineer("契約社員");
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";

        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"FIXED_TERM\","
                                + "\"employmentStartDate\":\"2026-04-01\",\"validFrom\":\"2026-04-01\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("雇用期間の終了日")));

        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"INDEFINITE\","
                                + "\"employmentStartDate\":\"2026-04-01\",\"employmentEndDate\":\"2027-03-31\","
                                + "\"validFrom\":\"2026-04-01\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("雇用期間の終了日")));
    }

    @Test
    @WithMockUser(roles = "管理者")
    void BP要員には登録できず理由が返る() throws Exception {
        long engineerId = insertEngineer("BP");
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";

        mockMvc.perform(get(base))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.employmentType").value("BP"))
                .andExpect(jsonPath("$.data.items.length()").value(0));

        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(FIXED_TERM_BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message",
                        containsString("派遣できるのは自社で雇用している人だけです")));
    }

    @Test
    @WithMockUser(roles = "マネージャー")
    void マネージャーは参照のみで書き込みは403() throws Exception {
        long engineerId = insertEngineer("正社員");
        insertEmployment(engineerId);
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";
        long id = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer_dispatch_employment WHERE engineer_id=?", Long.class, engineerId);

        mockMvc.perform(get(base))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.canEdit").value(false))
                .andExpect(jsonPath("$.data.items.length()").value(1));

        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(FIXED_TERM_BODY))
                .andExpect(status().isForbidden());
        mockMvc.perform(put(base + "/" + id).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(FIXED_TERM_BODY))
                .andExpect(status().isForbidden());
        mockMvc.perform(delete(base + "/" + id).with(csrf()))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "営業")
    void 営業は参照も書き込みも403() throws Exception {
        long engineerId = insertEngineer("正社員");
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";

        mockMvc.perform(get(base)).andExpect(status().isForbidden());
        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(FIXED_TERM_BODY))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "要員")
    void 要員は参照も書き込みも403() throws Exception {
        long engineerId = insertEngineer("正社員");
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";

        mockMvc.perform(get(base)).andExpect(status().isForbidden());
        mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(FIXED_TERM_BODY))
                .andExpect(status().isForbidden());
    }

    @Test
    @WithMockUser(roles = "HR")
    void versionが古い変更は409で存在しない要員は404() throws Exception {
        long engineerId = insertEngineer("正社員");
        insertEmployment(engineerId);
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";
        long id = jdbcTemplate.queryForObject(
                "SELECT id FROM t_engineer_dispatch_employment WHERE engineer_id=?", Long.class, engineerId);

        mockMvc.perform(put(base + "/" + id).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"INDEFINITE\","
                                + "\"employmentStartDate\":\"2026-04-01\",\"validFrom\":\"2026-04-01\","
                                + "\"version\":99}"))
                .andExpect(status().isConflict());

        mockMvc.perform(get("/api/engineers/999999/dispatch-employment"))
                .andExpect(status().isNotFound());
    }

    @Test
    @WithMockUser(username = "hr-audit", roles = "HR")
    void 登録変更削除は前後の値を監査へ残し賃金の文章そのものは出さない() throws Exception {
        long engineerId = insertEngineer("契約社員");
        String base = "/api/engineers/" + engineerId + "/dispatch-employment";
        String wageBefore = "賃金は月額30万円を基準とする";
        String wageAfter = "賃金は月額32万円を基準とする";

        String created = mockMvc.perform(post(base).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"FIXED_TERM\","
                                + "\"employmentStartDate\":\"2026-04-01\",\"employmentEndDate\":\"2027-03-31\","
                                + "\"continuousEmploymentStartDate\":\"2025-04-01\","
                                + "\"validFrom\":\"2026-04-01\",\"validTo\":\"2027-03-31\","
                                + "\"wageDeterminationDetail\":\"" + wageBefore + "\"}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        long id = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("id").asLong();

        mockMvc.perform(put(base + "/" + id).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"employmentTermType\":\"INDEFINITE\","
                                + "\"employmentStartDate\":\"2026-04-01\","
                                + "\"continuousEmploymentStartDate\":\"2025-04-01\","
                                + "\"validFrom\":\"2026-04-01\",\"version\":0,"
                                + "\"wageDeterminationDetail\":\"" + wageAfter + "\"}"))
                .andExpect(status().isOk());
        mockMvc.perform(delete(base + "/" + id).param("version", "1").with(csrf()))
                .andExpect(status().isOk());

        java.util.List<java.util.Map<String, Object>> rows = jdbcTemplate.queryForList(
                "SELECT username, method, application_code, before_state, after_state FROM t_audit_log "
                        + "WHERE reference_type = 'ENGINEER_DISPATCH_EMPLOYMENT' AND reference_id = ? ORDER BY id", id);
        org.junit.jupiter.api.Assertions.assertEquals(3, rows.size(), rows.toString());
        org.junit.jupiter.api.Assertions.assertEquals("DISPATCH_EMPLOYMENT_CREATED", rows.get(0).get("application_code"));
        org.junit.jupiter.api.Assertions.assertEquals("DISPATCH_EMPLOYMENT_UPDATED", rows.get(1).get("application_code"));
        org.junit.jupiter.api.Assertions.assertEquals("DISPATCH_EMPLOYMENT_DELETED", rows.get(2).get("application_code"));
        String before = String.valueOf(rows.get(1).get("before_state"));
        String after = String.valueOf(rows.get(1).get("after_state"));
        // 無期・有期と期間の前後が分かる
        org.junit.jupiter.api.Assertions.assertTrue(before.contains("term=FIXED_TERM"), before);
        org.junit.jupiter.api.Assertions.assertTrue(before.contains("2027-03-31"), before);
        org.junit.jupiter.api.Assertions.assertTrue(after.contains("term=INDEFINITE"), after);
        // 賃金の文章・金額そのものは監査へ出さず、変わったことは指紋で分かる
        for (java.util.Map<String, Object> row : rows) {
            String states = row.get("before_state") + "|" + row.get("after_state");
            org.junit.jupiter.api.Assertions.assertFalse(states.contains("30万円"), states);
            org.junit.jupiter.api.Assertions.assertFalse(states.contains("32万円"), states);
        }
        org.junit.jupiter.api.Assertions.assertTrue(before.contains("wage=set#"), before);
        org.junit.jupiter.api.Assertions.assertTrue(after.contains("wage=set#"), after);
        org.junit.jupiter.api.Assertions.assertNotEquals(
                before.substring(before.indexOf("wage=")), after.substring(after.indexOf("wage=")));
        org.junit.jupiter.api.Assertions.assertEquals("deleted", rows.get(2).get("after_state"));
    }

    private long insertEngineer(String employmentType) {
        jdbcTemplate.update("INSERT INTO t_engineer (tenant_id, full_name, employment_type, status) "
                + "VALUES ('default', '雇用条件確認用要員', ?, 'Bench')", employmentType);
        return jdbcTemplate.queryForObject(
                "SELECT MAX(id) FROM t_engineer WHERE full_name='雇用条件確認用要員'", Long.class);
    }

    private void insertEmployment(long engineerId) {
        jdbcTemplate.update("INSERT INTO t_engineer_dispatch_employment "
                + "(tenant_id, engineer_id, employment_term_type, employment_start_date, valid_from) "
                + "VALUES ('default', ?, 'INDEFINITE', '2026-04-01', '2026-04-01')", engineerId);
    }
}
