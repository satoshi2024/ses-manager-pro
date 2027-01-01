package com.ses.service;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginUser;
import com.ses.controller.api.UserApiController;
import com.ses.dto.user.SysUserListDto;
import com.ses.dto.user.SysUserWriteRequest;
import com.ses.service.accounting.AccountingTenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #1601: 利用者一覧の所属・紐付けと、主所属を付けたアカウントの作成（実在データは使わない）。 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class Issue1601UserAffiliationH2Test {

    @Autowired private UserApiController controller;
    @Autowired private JdbcTemplate jdbc;

    private Authentication admin;
    private Long organization;

    @BeforeEach
    void setUp() {
        AccountingTenantContextHolder.setTenantId("default");
        long adminId = insertUser("i1601-admin", "管理者");
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setId(adminId);
        user.setUsername("i1601-admin");
        user.setPassword("x");
        user.setRole("管理者");
        user.setStatus(1);
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        admin = new UsernamePasswordAuthenticationToken(new LoginUser(user, authorities, "default"), "n/a", authorities);
        SecurityContextHolder.getContext().setAuthentication(admin);
        jdbc.update("INSERT INTO m_organization_unit (legal_entity_id, code, name, type, valid_from, status, deleted_flag) "
                + "VALUES (1, 'I1601', '試験営業部', '事業部', '2020-01-01', '有効', 0)");
        if (jdbc.queryForObject("SELECT COUNT(*) FROM m_permission_group WHERE group_key = 'role-sales'", Integer.class) == 0) {
            jdbc.update("INSERT INTO m_permission_group (tenant_id, group_key, group_name, enabled, deleted_flag) "
                    + "VALUES ('default', 'role-sales', '#1601', 1, 0)");
        }
        organization = jdbc.queryForObject("SELECT id FROM m_organization_unit WHERE code = 'I1601'", Long.class);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        AccountingTenantContextHolder.clear();
    }

    @Test
    void 主所属を選んで作ると一覧に組織名が出る() {
        controller.save(request("i1601-sales", "営業", organization), admin, new MockHttpServletRequest());

        SysUserListDto row = row("i1601-sales");
        assertEquals(List.of("試験営業部"), row.getOrganizationNames());
        assertFalse(row.isOrganizationMissing());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM t_user_organization WHERE user_id = ? "
                + "AND organization_id = ? AND primary_flag = 1", Integer.class, row.getId(), organization));
    }

    @Test
    void 終わった所属と要員の紐付けを一覧で区別する() {
        long hr = insertUser("i1601-hr", "HR");
        jdbc.update("INSERT INTO t_user_organization (user_id, organization_id, primary_flag, valid_from, valid_to, deleted_flag) "
                + "VALUES (?, ?, 1, '2020-01-01', '2020-12-31', 0)", hr, organization);
        assertTrue(row("i1601-hr").isOrganizationMissing(), "終わった所属は今日の所属にしない");
        assertFalse(row("i1601-admin").isOrganizationMissing(), "管理者は所属が無くても登録できる");

        long member = insertUser("i1601-member", "要員");
        assertEquals(Boolean.FALSE, row("i1601-member").getEngineerLinked());
        jdbc.update("INSERT INTO t_engineer (tenant_id, legal_entity_id, full_name, initial_name, employment_type, status, deleted_flag) "
                + "VALUES ('default', 1, '試験 花子', 'S.H', '正社員', 'Bench', 0)");
        jdbc.update("INSERT INTO t_engineer_account_link (tenant_id, engineer_id, sys_user_id) "
                + "VALUES ('default', (SELECT MAX(id) FROM t_engineer), ?)", member);
        assertEquals("試験 花子", row("i1601-member").getEngineerName());
        assertFalse(row("i1601-member").isOrganizationMissing());
    }

    @Test
    void 要員の作成では主所属を受け付けない() {
        assertThrows(BusinessException.class, () -> controller.save(
                request("i1601-wrong", "要員", organization), admin, new MockHttpServletRequest()));
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM sys_user WHERE username = 'i1601-wrong'", Integer.class));
    }

    private SysUserListDto row(String username) {
        return controller.page(1, 10, username, null, null, admin).getData().getRecords().get(0);
    }

    private static SysUserWriteRequest request(String username, String role, Long organizationId) {
        SysUserWriteRequest request = new SysUserWriteRequest();
        request.setUsername(username);
        request.setRealName("試験 利用者");
        request.setRole(role);
        request.setPassword("Issue-1601-Test-2027");
        request.setOrganizationId(organizationId);
        return request;
    }

    private long insertUser(String username, String role) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, deleted_flag) "
                + "VALUES ('default', ?, 'x', ?, ?, 1, 0)", username, username, role);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }
}
