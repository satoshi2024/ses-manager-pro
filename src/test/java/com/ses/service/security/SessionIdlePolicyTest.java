package com.ses.service.security;

import com.ses.config.LoginModePolicy;
import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.entity.SysUser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.mock.web.MockServletContext;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** #1527: 操作しない時間を2時間にするのは、LOCAL の方式の一般の利用者だけ。 */
class SessionIdlePolicyTest {

    private final PersistentSessionProperties properties = new PersistentSessionProperties();
    private final OidcSecurityProperties oidc = new OidcSecurityProperties();
    private final LoginModePolicy mode = mock(LoginModePolicy.class);
    private SessionIdlePolicy policy;

    @BeforeEach
    void setUp() {
        oidc.setBreakGlassUsernames(Set.of("bg-ops"));
        when(mode.isLocal()).thenReturn(true);
        policy = new SessionIdlePolicy(properties, oidc, () -> mode);
    }

    @ParameterizedTest
    @ValueSource(strings = {"営業", "HR", "マネージャー", "要員"})
    void LOCALの一般の利用者は120分でOIDCの方式と方式の不明は30分のまま(String role) {
        Authentication login = login("employee", role);
        assertThat(policy.minutesFor(login)).isEqualTo(120);
        properties.setEmployeeIdleTimeoutMinutes(60);
        assertThat(policy.minutesFor(login)).as("設定で短くできる").isEqualTo(60);

        when(mode.isLocal()).thenReturn(false);
        assertThat(policy.minutesFor(login)).isEqualTo(30);
        assertThat(new SessionIdlePolicy(properties, oidc, () -> null).minutesFor(login)).isEqualTo(30);
    }

    @Test
    void 管理者と予約の口座と知らないロールと外部の認証は30分のまま() {
        assertThat(policy.minutesFor(login("ops", "管理者"))).isEqualTo(30);
        assertThat(policy.minutesFor(login("ops", "新しいロール"))).isEqualTo(30);
        assertThat(policy.minutesFor(login("ops", null))).isEqualTo(30);
        assertThat(policy.minutesFor(login("BG-Ops", "営業"))).as("緊急の口座").isEqualTo(30);
        assertThat(policy.minutesFor(login("admin", "営業"))).as("初期管理者").isEqualTo(30);
        OidcLoginUser federated = mock(OidcLoginUser.class);
        when(federated.getSysUser()).thenReturn(user("sso", "営業"));
        when(federated.getTenantId()).thenReturn("default");
        when(federated.getUsername()).thenReturn("sso");
        assertThat(policy.minutesFor(UsernamePasswordAuthenticationToken.authenticated(federated, null, List.of()))).isEqualTo(30);
        assertThat(policy.minutesFor(null)).isEqualTo(30);
    }

    /** servlet の側も同じ長さにし、同じ session で入り直した別の人へ前の人の長さを残さない。 */
    @Test
    void servletのsessionの長さはloginのたびに入れ直す() {
        MockServletContext servletContext = new MockServletContext();
        servletContext.setSessionTimeout(30);
        MockHttpSession session = new MockHttpSession(servletContext);
        int standard = 30 * 60;
        policy.applyTo(session, login("employee", "営業"));
        assertThat(session.getMaxInactiveInterval()).isEqualTo(120 * 60);
        policy.applyTo(session, login("ops", "管理者"));
        assertThat(session.getMaxInactiveInterval()).isEqualTo(standard);
        policy.applyTo(session, login("employee", "営業"));
        policy.resetToDefault(session);
        assertThat(session.getMaxInactiveInterval()).isEqualTo(standard);
    }

    private static Authentication login(String username, String role) {
        return UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user(username, role), List.of(), "default"), null, List.of());
    }

    private static SysUser user(String username, String role) {
        SysUser user = new SysUser();
        user.setId(7L);
        user.setUsername(username);
        user.setRole(role);
        return user;
    }
}
