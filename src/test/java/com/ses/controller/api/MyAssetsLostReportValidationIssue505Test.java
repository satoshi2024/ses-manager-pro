package com.ses.controller.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.BaseIntegrationTest;
import com.ses.entity.Engineer;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.EngineerAccountLinkService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.Map;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #505: 紛失報告の状況詳細が空白のみ・上限超過の場合、確認・処理の前に
 * 400 の入力エラーになることの回帰テスト。
 */
class MyAssetsLostReportValidationIssue505Test extends BaseIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private SysUserMapper sysUserMapper;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EngineerAccountLinkService engineerAccountLinkService;

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 空白のみと上限超過の状況詳細は400になる() throws Exception {
        AccountingTenantContextHolder.setTenantId("default");
        String suffix = String.valueOf(System.nanoTime());
        SysUser user = SysUser.builder()
                .username("eng505_" + suffix)
                .password("pass123")
                .realName("紛失 報告")
                .role("要員")
                .tenantId("default")
                .status(1)
                .build();
        sysUserMapper.insert(user);
        Engineer engineer = Engineer.builder()
                .fullName("紛失 報告")
                .tenantId("default")
                .employmentType("正社員")
                .status("稼動中")
                .build();
        engineerMapper.insert(engineer);
        jdbcTemplate.update("DELETE FROM t_engineer_account_link WHERE engineer_id = ? OR sys_user_id = ?",
                engineer.getId(), user.getId());
        engineerAccountLinkService.link(engineer.getId(), user.getId(), 1L);

        RequestPostProcessor auth = authentication(TenantTestSecurity.authentication(
                user.getId(), user.getUsername(), "default", "要員"));

        mockMvc.perform(post("/api/my/assets/report-lost")
                        .with(auth).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "assetId", 1, "incidentDetails", "   "))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));

        mockMvc.perform(post("/api/my/assets/report-lost")
                        .with(auth).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of(
                                "assetId", 1, "incidentDetails", "あ".repeat(2001)))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(400));
    }
}
