package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.config.LoginMode;
import com.ses.config.LoginModePolicy;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PrivilegedOperationStepUpInterceptor;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.SysUser;
import com.ses.service.security.impl.SessionAuthenticationAssuranceResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ENT-AUTH-F1 裁定7: 権限の高い操作に使える session と、管理の変更の直前の確認（LOCAL の方式）の判定。 */
class PrivilegedSessionPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-01T03:00:00Z");
    private static final String TENANT = "default";

    private final MockEnvironment environment = new MockEnvironment();
    private final OidcSecurityProperties oidc = new OidcSecurityProperties();
    private final StepUpService stepUp = mock(StepUpService.class);

    @BeforeEach
    void setUp() {
        oidc.setTenantId(TENANT);
        oidc.setBreakGlassUsernames(Set.of("emergency-01"));
    }

    @Test
    void prodのLOCALの方式は認証アプリで確かめたsessionだけで回復コードと24時間の制限と証拠なしは使えない() {
        production("LOCAL");
        PrivilegedSessionPolicy policy = policy();
        Authentication admin = local(1L, "ops-a");
        assertThat(policy.allows(admin, evidence(1L, MfaEvidenceMethod.TOTP, null))).isTrue();
        assertThat(policy.allows(admin, evidence(1L, MfaEvidenceMethod.RECOVERY_CODE, null))).as("回復コード").isFalse();
        assertThat(policy.allows(admin, evidence(1L, MfaEvidenceMethod.REMEMBERED_DEVICE, null))).as("覚えた端末（#1527）").isFalse();
        assertThat(policy.allows(admin, evidence(1L, MfaEvidenceMethod.TOTP, NOW.plus(Duration.ofHours(3)))))
                .as("回復コードから登録し直して24時間の間").isFalse();
        assertThat(policy.allows(admin, new MockHttpSession())).as("第二要素の証拠が無い").isFalse();
        assertThat(policy.allows(admin, evidence(2L, MfaEvidenceMethod.TOTP, null))).as("別の本人の証拠").isFalse();
        assertThat(policy.allows(admin, null)).as("session が無い").isFalse();
    }

    @Test
    void 緊急の口座とbootstrapのsessionはどの方式でも使えない() {
        production("LOCAL");
        PrivilegedSessionPolicy policy = policy();
        MockHttpSession incident = evidence(9L, MfaEvidenceMethod.TOTP, null);
        incident.setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 5L);
        assertThat(policy.allows(local(9L, "ops-x"), incident)).isFalse();
        assertThat(policy.allows(local(9L, "emergency-01"), evidence(9L, MfaEvidenceMethod.TOTP, null))).isFalse();
        MockHttpSession bootstrap = evidence(1L, MfaEvidenceMethod.TOTP, null);
        bootstrap.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        assertThat(policy.allows(local(1L, "admin"), bootstrap)).isFalse();
    }

    @Test
    void prodのOIDCの方式と方式なしのlocalのsessionは使えずprod以外は今までどおり使える() {
        production("OIDC");
        assertThat(policy().allows(local(1L, "ops-a"), evidence(1L, MfaEvidenceMethod.TOTP, null))).isFalse();
        production(null);
        assertThat(policy().allows(local(1L, "ops-a"), evidence(1L, MfaEvidenceMethod.TOTP, null))).isFalse();
        assertThat(PrivilegedSessionPolicy.withoutLoginMode(environment, provider(oidc))
                .allows(local(1L, "ops-a"), evidence(1L, MfaEvidenceMethod.TOTP, null))).isFalse();

        MockEnvironment dev = new MockEnvironment();
        dev.setActiveProfiles("dev");
        PrivilegedSessionPolicy devPolicy = PrivilegedSessionPolicy.withoutLoginMode(dev, provider(oidc));
        assertThat(devPolicy.allows(local(1L, "ops-a"), new MockHttpSession())).isTrue();
        assertThat(devPolicy.stepUpApplies(local(1L, "ops-a"), new MockHttpSession())).isFalse();
    }

    @Test
    void 直前の確認はprodのLOCALの方式のlocalのsessionだけでbootstrapのsessionを除く() {
        production("LOCAL");
        PrivilegedSessionPolicy policy = policy();
        assertThat(policy.stepUpApplies(local(1L, "ops-a"), evidence(1L, MfaEvidenceMethod.TOTP, null))).isTrue();
        assertThat(policy.stepUpApplies(local(9L, "emergency-01"), evidence(9L, MfaEvidenceMethod.TOTP, null)))
                .as("緊急の口座も確かめる").isTrue();
        MockHttpSession bootstrap = new MockHttpSession();
        bootstrap.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        assertThat(policy.stepUpApplies(local(1L, "admin"), bootstrap)).as("初回の bootstrap").isFalse();

        production("OIDC");
        assertThat(policy().stepUpApplies(local(1L, "ops-a"), evidence(1L, MfaEvidenceMethod.TOTP, null)))
                .as("OIDC の方式は変えない").isFalse();
    }

    @Test
    void 変更のAPIだけ確かめて古ければ確認を求め部品が無ければ拒む() throws Exception {
        production("LOCAL");
        PrivilegedSessionPolicy policy = policy();
        PrivilegedOperationStepUpInterceptor interceptor = new PrivilegedOperationStepUpInterceptor(provider(policy));
        Authentication admin = local(1L, "ops-a");
        SecurityContextHolder.getContext().setAuthentication(admin);
        try {
            HandlerMethod handler = new HandlerMethod(this, getClass().getDeclaredMethod("setUp"));
            MockHttpServletRequest read = request("GET");
            assertThat(interceptor.preHandle(read, new MockHttpServletResponse(), handler)).isTrue();
            verify(stepUp, never()).requireRecentTotp(any(), any());

            MockHttpServletRequest write = request("PUT");
            doThrow(new StepUpRequiredException()).when(stepUp).requireRecentTotp(admin, write);
            assertThatThrownBy(() -> interceptor.preHandle(write, new MockHttpServletResponse(), handler))
                    .isInstanceOf(StepUpRequiredException.class);
            assertThat(PrivilegedOperationStepUpInterceptor.PATHS).contains("/api/users/**",
                    "/api/privacy/**", "/api/system-configs/**", "/api/identity-providers/**",
                    "/api/security/break-glass/**", "/api/permission-groups/**", "/api/role-menus/**",
                    "/api/security/mfa/*/reset", "/api/profile/password", "/api/external-accounts/**",
                    "/api/accounting/connections/**", "/integrations/freee/**", "/api/admin/nf02-nf03/ownership-repair/**",
                    "/api/organizations/**");

            PrivilegedSessionPolicy withoutStepUp = new PrivilegedSessionPolicy(new SessionAuthenticationAssuranceResolver(),
                    environment, provider(loginMode()), provider(oidc), provider(null), Clock.fixed(NOW, ZoneId.of("Asia/Tokyo")));
            assertThatThrownBy(() -> withoutStepUp.requireStepUp(admin, request("POST")))
                    .isInstanceOfSatisfying(BusinessException.class,
                            denied -> assertThat(denied.getMessageKey()).isEqualTo("error.mfa.reauthenticationRequired"));

            // 初回・再設定の後のパスワードの変更（変更の画面だけに止められた session）は確かめない（確認の API も止められているため）
            MockHttpServletRequest forced = new MockHttpServletRequest("PUT", "/api/profile/password");
            forced.setSession(evidence(1L, MfaEvidenceMethod.TOTP, null));
            forced.getSession().setAttribute(com.ses.config.PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE,
                    Boolean.TRUE);
            doThrow(new StepUpRequiredException()).when(stepUp).requireRecentTotp(admin, forced);
            assertThat(interceptor.preHandle(forced, new MockHttpServletResponse(), handler)).isTrue();
            MockHttpServletRequest voluntary = new MockHttpServletRequest("PUT", "/api/profile/password");
            voluntary.setSession(evidence(1L, MfaEvidenceMethod.TOTP, null));
            doThrow(new StepUpRequiredException()).when(stepUp).requireRecentTotp(admin, voluntary);
            assertThatThrownBy(() -> interceptor.preHandle(voluntary, new MockHttpServletResponse(), handler))
                    .as("自分で替える時は確かめる").isInstanceOf(StepUpRequiredException.class);

            production("OIDC");
            assertThatCode(() -> policy().requireStepUp(admin, request("POST"))).doesNotThrowAnyException();
        } finally {
            SecurityContextHolder.clearContext();
        }
    }

    private MockHttpServletRequest request(String method) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, "/api/users/2");
        request.setSession(evidence(1L, MfaEvidenceMethod.TOTP, null));
        return request;
    }

    private void production(String mode) {
        environment.setActiveProfiles("prod");
        if (mode == null) {
            environment.getPropertySources().remove("mockProperties");
            environment.getPropertySources().addFirst(new org.springframework.core.env.MapPropertySource("none", Map.of()));
        } else {
            environment.setProperty(LoginMode.PROPERTY, mode);
        }
    }

    private LoginModePolicy loginMode() {
        return new LoginModePolicy(environment, Map::of, Properties::new);
    }

    private PrivilegedSessionPolicy policy() {
        return new PrivilegedSessionPolicy(new SessionAuthenticationAssuranceResolver(), environment, provider(loginMode()),
                provider(oidc), provider(stepUp), Clock.fixed(NOW, ZoneId.of("Asia/Tokyo")));
    }

    private static MockHttpSession evidence(Long userId, MfaEvidenceMethod method, Instant restrictedUntil) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE,
                new MfaSessionEvidence(userId, TENANT, method, NOW.minusSeconds(30), restrictedUntil));
        return session;
    }

    private static Authentication local(Long id, String username) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole("管理者");
        user.setStatus(1);
        user.setTenantId(TENANT);
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_管理者"));
        return UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user, authorities, TENANT), null, authorities);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }
}
