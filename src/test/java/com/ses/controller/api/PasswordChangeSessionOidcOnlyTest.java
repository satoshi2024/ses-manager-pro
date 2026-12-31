package com.ses.controller.api;

import com.ses.config.OidcLoginUser;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.SysUser;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.PersistentSessionService;
import com.ses.test.TenantTestSecurity;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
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
 * ENT-AUTH-A: 通常の local login が無い環境（今の prod。OIDC だけ）では、OIDC の利用者のパスワードは login に使えない。管理者が設定しても・
 * 本人が変えても、OIDC で入った session は従来どおり残る（振舞いを変えない）。パスワードが login に使える口座（break-glass・初期管理者
 * {@code admin}）だけは、同じ環境でも失効させる。
 */
@SpringBootTest(properties = {
        "app.security.oidc.local-login-enabled=false",
        "app.security.oidc.break-glass-usernames=" + PasswordChangeSessionOidcOnlyTest.BREAK_GLASS
})
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@Sql(scripts = "/sql/permission-group-seed-h2.sql")
class PasswordChangeSessionOidcOnlyTest {

    static final String BREAK_GLASS = "pwoidc-breakglass";
    private static final String PASSWORD = "Initial2026x";
    private static final String NEW_PASSWORD = "Changed2026x";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private SysUserMapper sysUserMapper;
    @Autowired
    private PersistentSessionService persistentSessionService;

    private final String suffix = UUID.randomUUID().toString().substring(0, 8);
    private Authentication operator;

    @BeforeEach
    void setUp() {
        Long operatorId = insertAdministrator("pwoidc-op-" + suffix);
        operator = TenantTestSecurity.authentication(operatorId, "pwoidc-op-" + suffix, "default", "管理者");
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 管理者がOIDCの利用者のパスワードを設定してもOIDCのsessionは残る() throws Exception {
        String username = "pwoidc-" + suffix;
        Long userId = insertAdministrator(username);
        Authentication oidc = oidcAuthentication(userId);
        MockHttpSession session = registeredSession(oidc);

        setPassword(userId, username);

        assertThat(password(userId)).isEqualTo(NEW_PASSWORD);
        assertThat(revokeReasons(userId)).isEmpty();
        mockMvc.perform(get("/api/notifications").session(session).with(authentication(oidc))).andExpect(status().isOk());
    }

    @Test
    void OIDCの利用者の本人の変更でも他のsessionは残る() throws Exception {
        Long userId = insertAdministrator("pwoidc-" + suffix);
        Authentication oidc = oidcAuthentication(userId);
        MockHttpSession current = registeredSession(oidc);
        MockHttpSession other = registeredSession(oidc);

        mockMvc.perform(put("/api/profile/password").session(current).with(authentication(oidc)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + NEW_PASSWORD + "\"}"))
                .andExpect(status().isOk());

        assertThat(password(userId)).isEqualTo(NEW_PASSWORD);
        assertThat(revokeReasons(userId)).isEmpty();
        mockMvc.perform(get("/api/notifications").session(other).with(authentication(oidc))).andExpect(status().isOk());
    }

    /** 対照: 同じ環境で、パスワードが login に使える口座は失効させる（失効の仕組みそのものは動いている）。 */
    @Test
    void パスワードがloginに使える口座は同じ環境でも管理者の設定で失効させる() throws Exception {
        Long breakGlassId = insertAdministrator(BREAK_GLASS);
        registeredSession(TenantTestSecurity.authentication(breakGlassId, BREAK_GLASS, "default", "管理者"));
        setPassword(breakGlassId, BREAK_GLASS);
        assertThat(revokeReasons(breakGlassId)).containsExactly("PASSWORD_SET_BY_ADMINISTRATOR");

        String bootstrap = ProductionBootstrapMode.BOOTSTRAP_USERNAME;
        Long adminId = jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, bootstrap);
        registeredSession(TenantTestSecurity.authentication(adminId, bootstrap, "default", "管理者"));
        setPassword(adminId, bootstrap);
        assertThat(revokeReasons(adminId)).contains("PASSWORD_SET_BY_ADMINISTRATOR");
    }

    // ---------------------------------------------------------------- helper

    private void setPassword(Long userId, String username) throws Exception {
        mockMvc.perform(put("/api/users/{id}", userId).with(authentication(operator)).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"username\":\"" + username + "\",\"version\":"
                                + jdbc.queryForObject("SELECT version FROM sys_user WHERE id = ?",
                                        Integer.class, userId)
                                + ",\"password\":\"" + NEW_PASSWORD + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200));
    }

    private Authentication oidcAuthentication(Long userId) {
        SysUser user = sysUserMapper.selectById(userId);
        var authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        OidcIdToken idToken = OidcIdToken.withTokenValue("pwoidc-id-token").subject("sub-" + userId)
                .issuer("https://idp.invalid/tenant").issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300)).build();
        OidcLoginUser principal = new OidcLoginUser(user, new DefaultOidcUser(authorities, idToken), authorities);
        return new OAuth2AuthenticationToken(principal, authorities, "enterprise");
    }

    private MockHttpSession registeredSession(Authentication authentication) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/login/oauth2/code/enterprise");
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

    private List<String> revokeReasons(Long userId) {
        return jdbc.queryForList("SELECT revoke_reason FROM t_user_session WHERE user_id = ? AND revoked_at IS NOT NULL "
                + "ORDER BY id", String.class, userId);
    }

    private String password(Long userId) {
        return jdbc.queryForObject("SELECT password FROM sys_user WHERE id = ?", String.class, userId);
    }

    private Long insertAdministrator(String username) {
        jdbc.update("INSERT INTO sys_user (tenant_id, username, password, real_name, role, status, failed_count, "
                + "password_change_required, deleted_flag) VALUES ('default', ?, ?, ?, '管理者', 1, 0, 0, 0)",
                username, PASSWORD, username);
        return jdbc.queryForObject("SELECT id FROM sys_user WHERE username = ?", Long.class, username);
    }
}
