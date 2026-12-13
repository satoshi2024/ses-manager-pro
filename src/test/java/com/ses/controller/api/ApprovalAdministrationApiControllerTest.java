package com.ses.controller.api;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import com.ses.config.LoginUser;
import com.ses.entity.SysUser;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** R4-P1-01: route/responsibility管理APIの不正入力をHTTP契約で固定する。 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class ApprovalAdministrationApiControllerTest {

    @Autowired
    private MockMvc mockMvc;

    private RequestPostProcessor admin() {
        SysUser user = SysUser.builder().username("approval-admin").role("管理者")
                .status(1).tenantId("default").build();
        user.setId(1L);
        LoginUser principal = new LoginUser(user,
                java.util.List.of(new SimpleGrantedAuthority("ROLE_管理者")));
        return SecurityMockMvcRequestPostProcessors.authentication(
                new UsernamePasswordAuthenticationToken(principal, null, principal.getAuthorities()));
    }

    @Test
    void routeの不正approverTypeは400で返す() throws Exception {
        mockMvc.perform(post("/api/approval/routes")
                        .with(admin()).with(csrf())
                        .contentType("application/json")
                        .content("""
                                {
                                  "requestType": "quotation.submit",
                                  "validFrom": "2026-01-01",
                                  "steps": [{"stepNo": 1, "parallelGroup": 1, "approverType": "UNKNOWN"}]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void routeの逆期間は400で返す() throws Exception {
        mockMvc.perform(post("/api/approval/routes")
                        .with(admin()).with(csrf())
                        .contentType("application/json")
                        .content("""
                                {
                                  "requestType": "contract.activate",
                                  "validFrom": "2026-01-02",
                                  "validTo": "2026-01-01",
                                  "steps": [{"stepNo": 1, "parallelGroup": 1, "approverType": "USER", "approverValue": "1"}]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void 存在しない申請種別とロール条件は400で返す() throws Exception {
        mockMvc.perform(post("/api/approval/routes")
                        .with(admin()).with(csrf())
                        .contentType("application/json")
                        .content("""
                                {
                                  "requestType": "qa4.test",
                                  "applicantRoleCondition": "QA4ロール",
                                  "validFrom": "2099-01-01",
                                  "steps": [{"stepNo": 1, "parallelGroup": 1, "approverType": "ROLE", "approverValue": "管理者"}]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.message", containsString("申請種別が不正")));
        mockMvc.perform(post("/api/approval/routes")
                        .with(admin()).with(csrf())
                        .contentType("application/json")
                        .content("""
                                {
                                  "requestType": "quotation.submit",
                                  "applicantRoleCondition": "QA4ロール",
                                  "validFrom": "2099-01-01",
                                  "steps": [{"stepNo": 1, "parallelGroup": 1, "approverType": "ROLE", "approverValue": "管理者"}]
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message", containsString("ロールが不正")));
    }

    @Test
    void 申請種別の選択肢APIは実在する種別だけを返す() throws Exception {
        mockMvc.perform(get("/api/approval/routes/request-types").with(admin()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data", hasItem("quotation.submit")))
                .andExpect(jsonPath("$.data", not(hasItem("qa4.test"))));
    }

    @Test
    void responsibilityの不正typeは400で返す() throws Exception {
        mockMvc.perform(post("/api/approval/responsibilities")
                        .with(admin()).with(csrf())
                        .contentType("application/json")
                        .content("""
                                {
                                  "responsibilityType": "UNKNOWN",
                                  "userId": 1,
                                  "validFrom": "2026-01-01"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void responsibilityの不存在組織は404で返す() throws Exception {
        mockMvc.perform(post("/api/approval/responsibilities")
                        .with(admin()).with(csrf())
                        .contentType("application/json")
                        .content("""
                                {
                                  "responsibilityType": "ORGANIZATION_MANAGER",
                                  "organizationId": 999999999,
                                  "userId": 1,
                                  "validFrom": "2026-01-01"
                                }
                                """))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    void responsibilityの無効userは400で返す() throws Exception {
        mockMvc.perform(post("/api/approval/responsibilities")
                        .with(admin()).with(csrf())
                        .contentType("application/json")
                        .content("""
                                {
                                  "responsibilityType": "FINANCE_MANAGER",
                                  "userId": 999999999,
                                  "validFrom": "2026-01-01"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }

    @Test
    void responsibilityの逆期間はHTTP400かつApiResultcode400で返す() throws Exception {
        mockMvc.perform(post("/api/approval/responsibilities")
                        .with(admin()).with(csrf())
                        .contentType("application/json")
                        .content("""
                                {
                                  "responsibilityType": "FINANCE_MANAGER",
                                  "userId": 1,
                                  "validFrom": "2026-01-02",
                                  "validTo": "2026-01-01"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }
}
