package com.ses.controller.api;

import com.ses.service.security.PersistentSessionService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * ENT-AUTH-A: パスワードが login に使える利用者（local login が有効）は、パスワードを変えた時に古いパスワードで入った session を
 * 失効させる。本人の変更は今の session 以外、管理者の設定は全て。実 {@code SecurityFilterChain}・実 {@link PersistentSessionService}・H2 で、
 * 失効した session の要求が実際に 401 になることまで見る。
 */
@SpringBootTest(properties = "app.security.oidc.local-login-enabled=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
class PasswordChangeSessionRevocationTest {

    private static final String PASSWORD = "Initial2026x";
    private static final String NEW_PASSWORD = "Changed2026x";
    private static final String PROBE = "/api/notifications";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private PersistentSessionService persistentSessionService;
    @Autowired
    private com.ses.service.SysUserService sysUserService;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private UsernamePasswordAuthenticationToken target;
    private UsernamePasswordAuthenticationToken operator;
    private Long targetId;
    private MockHttpSession current;
    private MockHttpSession other;
    private MockHttpSession operatorSession;

    @BeforeEach
    void setUp() {
        targetId = insertAdministrator("pwrev-" + suffix);
        target = TenantTestSecurity.authentication(targetId, "pwrev-" + suffix, "default", "管理者");
        Long operatorId = insertAdministrator("pwrev-op-" + suffix);
        operator = TenantTestSecurity.authentication(operatorId, "pwrev-op-" + suffix, "default", "管理者");
        current = registeredSession(target);
        other = registeredSession(target);
        operatorSession = registeredSession(operator);
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 本人の変更は今のsession以外を失効させる() throws Exception {
        assertUsable(current, target);
        assertUsable(other, target);

        changeOwnPassword(PASSWORD).andExpect(status().isOk()).andExpect(jsonPath("$.code").value(200));

        assertThat(password()).isEqualTo(NEW_PASSWORD);
        assertThat(revokeReasons(targetId)).containsExactly("PASSWORD_CHANGED");
        assertUsable(current, target);
        assertRevoked(other, target);
        // 他の利用者の session には触れない
        assertUsable(operatorSession, operator);
    }

    @Test
    void 本人の変更に失敗した時は失効させない() throws Exception {
        changeOwnPassword("wrong-" + PASSWORD).andExpect(status().isBadRequest());

        assertThat(password()).isEqualTo(PASSWORD);
        assertThat(revokeReasons(targetId)).isEmpty();
        assertUsable(other, target);
    }

    @Test
    void 管理者の設定は対象の全てのsessionを失効させ操作者のsessionには触れない() throws Exception {
        assertUsable(current, target);

        adminUpdate("{\"username\":\"pwrev-" + suffix + "\",\"password\":\"" + NEW_PASSWORD + "\"}");

        assertThat(password()).isEqualTo(NEW_PASSWORD);
        assertThat(revokeReasons(targetId)).containsExactly("PASSWORD_SET_BY_ADMINISTRATOR",
                "PASSWORD_SET_BY_ADMINISTRATOR");
        assertRevoked(current, target);
        assertRevoked(other, target);
        assertUsable(operatorSession, operator);
    }

    /** review P3-3: 管理者が自分のパスワードを利用者管理から設定すると、今の session も失効する（設計どおり。runbook §5.2）。 */
    @Test
    void 管理者が自分のパスワードを利用者管理から設定すると今のsessionも失効する() throws Exception {
        Long operatorId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class,
                "pwrev-op-" + suffix);
        mockMvc.perform(put("/api/users/{id}", operatorId).session(operatorSession).with(authentication(operator))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"pwrev-op-" + suffix + "\",\"password\":\"" + NEW_PASSWORD + "\"}"))
                .andExpect(status().isOk());

        assertThat(revokeReasons(operatorId)).containsExactly("PASSWORD_SET_BY_ADMINISTRATOR");
        assertRevoked(operatorSession, operator);
        assertUsable(current, target);
    }

    /**
     * review P3-4: session を失効できなければ、管理者の設定も本人の変更も失敗させる（古いパスワードで入った session を残したまま
     * パスワードだけを変えない）。
     */
    @Test
    void sessionを失効できなければ管理者の設定も本人の変更も失敗する() {
        Object serviceTarget = org.springframework.test.util.AopTestUtils.getUltimateTargetObject(sysUserService);
        Object provider = org.springframework.test.util.ReflectionTestUtils.getField(serviceTarget,
                "persistentSessionServiceProvider");
        org.springframework.beans.factory.support.DefaultListableBeanFactory empty =
                new org.springframework.beans.factory.support.DefaultListableBeanFactory();
        com.ses.entity.SysUser update = new com.ses.entity.SysUser();
        update.setPassword(NEW_PASSWORD);
        SecurityContextHolder.getContext().setAuthentication(operator);
        try {
            org.springframework.test.util.ReflectionTestUtils.setField(serviceTarget, "persistentSessionServiceProvider",
                    empty.getBeanProvider(PersistentSessionService.class));
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> com.ses.service.accounting.AccountingTenantContextHolder.runWithTenant("default",
                                    () -> sysUserService.updateUser(targetId, update, operator)))
                    .isInstanceOf(IllegalStateException.class).hasMessageContaining("session");
        } finally {
            org.springframework.test.util.ReflectionTestUtils.setField(serviceTarget, "persistentSessionServiceProvider",
                    provider);
        }
    }

    @Test
    void パスワードを含まない更新と空のパスワードの更新は失効させない() throws Exception {
        adminUpdate("{\"username\":\"pwrev-" + suffix + "\",\"realName\":\"氏名だけ\"}");
        adminUpdate("{\"username\":\"pwrev-" + suffix + "\",\"password\":\"\"}");

        assertThat(password()).isEqualTo(PASSWORD);
        assertThat(revokeReasons(targetId)).isEmpty();
        assertUsable(current, target);
        assertUsable(other, target);
    }

    // ---------------------------------------------------------------- helper

    private org.springframework.test.web.servlet.ResultActions changeOwnPassword(String currentPassword) throws Exception {
        return mockMvc.perform(put("/api/profile/password").session(current).with(authentication(target)).with(csrf())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"currentPassword\":\"" + currentPassword + "\",\"newPassword\":\"" + NEW_PASSWORD + "\"}"));
    }

    private void adminUpdate(String body) throws Exception {
        mockMvc.perform(put("/api/users/{id}", targetId).session(operatorSession).with(authentication(operator))
                        .with(csrf()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    private MockHttpSession registeredSession(UsernamePasswordAuthenticationToken authentication) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/login");
        MockHttpSession session = new MockHttpSession();
        request.setSession(session);
        SecurityContextHolder.getContext().setAuthentication(authentication);
        try {
            persistentSessionService.register(request, authentication);
        } finally {
            SecurityContextHolder.clearContext();
        }
        assertThat(session.getAttribute(PersistentSessionService.TRACKED_ATTRIBUTE)).isEqualTo(Boolean.TRUE);
        return session;
    }

    private void assertUsable(MockHttpSession session, UsernamePasswordAuthenticationToken principal) throws Exception {
        mockMvc.perform(get(PROBE).session(session).with(authentication(principal))).andExpect(status().isOk());
    }

    private void assertRevoked(MockHttpSession session, UsernamePasswordAuthenticationToken principal) throws Exception {
        mockMvc.perform(get(PROBE).session(session).with(authentication(principal)))
                .andExpect(status().isUnauthorized());
    }

    private List<String> revokeReasons(Long userId) {
        return jdbc.queryForList("SELECT revoke_reason FROM t_user_session WHERE user_id = ? AND revoked_at IS NOT NULL "
                + "ORDER BY id", String.class, userId);
    }

    private String password() {
        return jdbc.queryForObject("SELECT password FROM sys_user WHERE id = ?", String.class, targetId);
    }

    private Long insertAdministrator(String username) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, ?, ?, '管理者', 1, 0, 0, 0)",
                username, PASSWORD, username);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }
}
