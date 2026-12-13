package com.ses.controller.api;

import com.ses.BaseIntegrationTest;
import com.ses.entity.Engineer;
import com.ses.entity.ExternalAccountReference;
import com.ses.entity.SysUser;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.ExternalAccountReferenceMapper;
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

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.not;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * #503: 組織・法人に紐付かない要員ロールでも GET /api/my/assets が403にならず、
 * 本人の付与アカウントだけが返ることの回帰テスト。
 */
class MyAssetsEngineerRoleIssue503Test extends BaseIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private SysUserMapper sysUserMapper;
    @Autowired private EngineerMapper engineerMapper;
    @Autowired private ExternalAccountReferenceMapper accountMapper;
    @Autowired private JdbcTemplate jdbcTemplate;
    @Autowired private EngineerAccountLinkService engineerAccountLinkService;

    @AfterEach
    void clearTenantContext() {
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 法人に紐付かない要員でも本人のアカウントだけ取得できる() throws Exception {
        AccountingTenantContextHolder.setTenantId("default");
        String suffix = String.valueOf(System.nanoTime());
        SysUser user = SysUser.builder()
                .username("eng503_" + suffix)
                .password("pass123")
                .realName("貸与 確認")
                .role("要員")
                .tenantId("default")
                .status(1)
                .build();
        sysUserMapper.insert(user);
        // 法人・組織への紐付けは意図的に作らない（#503の再現条件）。

        Engineer engineer = Engineer.builder()
                .fullName("貸与 確認")
                .tenantId("default")
                .employmentType("正社員")
                .status("稼動中")
                .build();
        engineerMapper.insert(engineer);
        Engineer other = Engineer.builder()
                .fullName("他人 要員")
                .tenantId("default")
                .employmentType("正社員")
                .status("稼動中")
                .build();
        engineerMapper.insert(other);

        jdbcTemplate.update("DELETE FROM t_engineer_account_link WHERE engineer_id = ? OR sys_user_id = ?",
                engineer.getId(), user.getId());
        engineerAccountLinkService.link(engineer.getId(), user.getId(), 1L);

        accountMapper.insert(ExternalAccountReference.builder()
                .tenantId("default")
                .legalEntityId(1L)
                .systemId(999001L)
                .accountIdentifier("mine-" + suffix + "@example.com")
                .assigneeType("ENGINEER")
                .assigneeId(engineer.getId())
                .permissionLevel("MEMBER")
                .status("ACTIVE")
                .build());
        accountMapper.insert(ExternalAccountReference.builder()
                .tenantId("default")
                .legalEntityId(1L)
                .systemId(999001L)
                .accountIdentifier("other-" + suffix + "@example.com")
                .assigneeType("ENGINEER")
                .assigneeId(other.getId())
                .permissionLevel("MEMBER")
                .status("ACTIVE")
                .build());

        mockMvc.perform(get("/api/my/assets")
                        .with(authentication(TenantTestSecurity.authentication(
                                user.getId(), user.getUsername(), "default", "要員")))
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.accounts[*].accountIdentifier")
                        .value(hasItem("mine-" + suffix + "@example.com")))
                .andExpect(jsonPath("$.data.accounts[*].accountIdentifier")
                        .value(not(hasItem("other-" + suffix + "@example.com"))));
    }
}
