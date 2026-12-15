package com.ses.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.BaseIntegrationTest;
import com.ses.entity.Engineer;
import com.ses.mapper.EngineerMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;

import java.util.HashMap;
import java.util.Map;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 要員経歴API（/api/engineers/{id}/careers）の入力検証。
 * 列長を超える文字列は500ではなく項目別の入力エラー（400）にする（#510）。
 */
@Sql("/sql/engineer-schema-h2.sql")
class EngineerCareerApiValidationTest extends BaseIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private EngineerMapper engineerMapper;

    @Autowired
    private ObjectMapper objectMapper;

    private Long engineerId;

    @BeforeEach
    void setUp() {
        Engineer e = Engineer.builder().fullName("経歴 検証").status("稼動中").build();
        engineerMapper.insert(e);
        engineerId = e.getId();
    }

    private Map<String, Object> careerPayload() {
        Map<String, Object> body = new HashMap<>();
        body.put("periodFrom", "2025-05-01");
        body.put("projectName", "QA経歴");
        body.put("teamSize", 5);
        return body;
    }

    private void postCareerExpectBadRequest(Map<String, Object> body, String expectedMessage) throws Exception {
        mockMvc.perform(post("/api/engineers/" + engineerId + "/careers")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message").value(containsString(expectedMessage)));
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 案件名が200文字を超えると項目別の入力エラーになり保存されない() throws Exception {
        Map<String, Object> body = careerPayload();
        body.put("projectName", "あ".repeat(201));
        postCareerExpectBadRequest(body, "プロジェクト名は200文字以内で入力してください");

        mockMvc.perform(get("/api/engineers/" + engineerId + "/careers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 役割_業種_使用技術の上限超過も項目別の入力エラーになる() throws Exception {
        Map<String, Object> role = careerPayload();
        role.put("role", "x".repeat(101));
        postCareerExpectBadRequest(role, "役割は100文字以内で入力してください");

        Map<String, Object> industry = careerPayload();
        industry.put("clientIndustry", "x".repeat(101));
        postCareerExpectBadRequest(industry, "業種は100文字以内で入力してください");

        Map<String, Object> tech = careerPayload();
        tech.put("techStack", "x".repeat(501));
        postCareerExpectBadRequest(tech, "使用技術は500文字以内で入力してください");
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void 上限ちょうどの値は保存できる() throws Exception {
        Map<String, Object> body = careerPayload();
        body.put("projectName", "あ".repeat(200));
        body.put("role", "x".repeat(100));
        mockMvc.perform(post("/api/engineers/" + engineerId + "/careers")
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    @Test
    @WithMockUser(username = "admin", roles = "管理者")
    void チーム規模が0以下だと入力エラーになり保存されない() throws Exception {
        Map<String, Object> negative = careerPayload();
        negative.put("teamSize", -5);
        postCareerExpectBadRequest(negative, "チーム規模は1以上で入力してください");

        Map<String, Object> zero = careerPayload();
        zero.put("teamSize", 0);
        postCareerExpectBadRequest(zero, "チーム規模は1以上で入力してください");

        mockMvc.perform(get("/api/engineers/" + engineerId + "/careers"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.length()").value(0));
    }
}
