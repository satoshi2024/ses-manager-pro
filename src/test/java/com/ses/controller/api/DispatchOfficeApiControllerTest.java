package com.ses.controller.api;

import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 派遣元事業所API（#1020）の到達可否。group未割当の利用者でも、
 * 管理者・HRだけが通り、マネージャー・営業・要員は403になること
 * （action権限のlegacy制限とserviceのrole確認の両方が効く）。
 */
@SpringBootTest
@ActiveProfiles("test")
@AutoConfigureMockMvc
@Transactional
class DispatchOfficeApiControllerTest {

    private static final String OFFICES = "/api/dispatch-management/offices";
    private static final String LEGAL_ENTITIES = "/api/dispatch-management/legal-entities";
    private static final String BODY = "{\"name\":\"API確認用事業所\",\"legalEntityId\":987102010,"
            + "\"licenseNumber\":\"派13-000000\",\"licenseValidTo\":\"2030-03-31\","
            + "\"fiscalYearEndMonth\":3,\"defaultFlag\":true,\"status\":\"ACTIVE\"}";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private org.springframework.jdbc.core.JdbcTemplate jdbcTemplate;

    @Test
    void HRは一覧と登録ができ管理者も一覧できる() throws Exception {
        jdbcTemplate.update("INSERT INTO t_issuer_profile (legal_entity_id, legal_name) VALUES (987102010, '架空法人API')");
        mockMvc.perform(get(LEGAL_ENTITIES).with(auth(987_102_101L, "HR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[?(@.id == 987102010 && @.name == '架空法人API')]").exists());
        mockMvc.perform(post(OFFICES).with(auth(987_102_101L, "HR")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.name").value("API確認用事業所"))
                .andExpect(jsonPath("$.data.defaultFlag").value(1));

        mockMvc.perform(get(OFFICES).with(auth(987_102_101L, "HR")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
        mockMvc.perform(get(OFFICES).with(auth(987_102_100L, "管理者")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    void マネージャーと営業と要員は一覧登録削除とも403() throws Exception {
        long userId = 987_102_110L;
        for (String role : new String[]{"マネージャー", "営業", "要員"}) {
            mockMvc.perform(get(LEGAL_ENTITIES).with(auth(userId, role)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(get(OFFICES).with(auth(userId, role)))
                    .andExpect(status().isForbidden());
            mockMvc.perform(post(OFFICES).with(auth(userId, role)).with(csrf())
                            .contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isForbidden());
            mockMvc.perform(delete(OFFICES + "/1").with(auth(userId, role)).with(csrf()))
                    .andExpect(status().isForbidden());
            userId++;
        }
    }

    @Test
    void 事業所名なしと事業年度末月の範囲外は400() throws Exception {
        mockMvc.perform(post(OFFICES).with(auth(987_102_101L, "HR")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"  \"}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(OFFICES).with(auth(987_102_101L, "HR")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"範囲外確認用事業所\",\"fiscalYearEndMonth\":13}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post(OFFICES).with(auth(987_102_101L, "HR")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"日付確認用事業所\",\"licenseValidTo\":\"2030-13-01\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void 既定文は初期値空で登録でき状態変更でも消えない() throws Exception {
        // #1024: 既定文の初期値は空（システムが法的な文案を決めない）
        String created = mockMvc.perform(post(OFFICES).with(auth(987_102_120L, "HR")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"既定文確認用事業所\",\"status\":\"ACTIVE\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defaultComplaintHandlingDetail").value(
                        org.hamcrest.Matchers.nullValue()))
                .andReturn().getResponse().getContentAsString();
        long id = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("id").asLong();
        int version = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(created).path("data").path("version").asInt();

        String withDefaults = "{\"name\":\"既定文確認用事業所\",\"status\":\"ACTIVE\","
                + "\"defaultComplaintHandlingDetail\":\"苦情の既定文\","
                + "\"defaultContractTerminationStabilityDetail\":\"解除時の既定文\","
                + "\"defaultDisputePreventionDetail\":\"紛争防止の既定文\","
                + "\"version\":" + version + "}";
        mockMvc.perform(put(OFFICES + "/" + id).with(auth(987_102_120L, "HR")).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(withDefaults))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.defaultComplaintHandlingDetail").value("苦情の既定文"))
                .andExpect(jsonPath("$.data.defaultContractTerminationStabilityDetail")
                        .value("解除時の既定文"))
                .andExpect(jsonPath("$.data.defaultDisputePreventionDetail")
                        .value("紛争防止の既定文"));
    }

    private RequestPostProcessor auth(long userId, String role) {
        return authentication(TenantTestSecurity.authentication(
                userId, "dispatch-office-" + userId, "default", role));
    }
}
