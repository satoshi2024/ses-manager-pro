package com.ses.service.security;

import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import com.ses.config.ProductionBootstrapMode;
import com.ses.entity.SysUser;
import com.ses.service.security.AuthenticationAssurance.Level;
import com.ses.service.security.impl.SessionAuthenticationAssuranceResolver;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** ENT-AUTH-D A1: 主体と session から認証の強さを返す唯一の部品。本人に結び付いた証拠だけを認め、IdP と local を互いに代用しない。 */
class SessionAuthenticationAssuranceResolverTest {

    private static final Instant NOW = Instant.parse("2026-11-29T01:00:00Z");
    private static final List<SimpleGrantedAuthority> ADMIN = List.of(new SimpleGrantedAuthority("ROLE_管理者"));

    private final SessionAuthenticationAssuranceResolver resolver = new SessionAuthenticationAssuranceResolver();

    @Test
    void localの主体は本人のTOTPか回復コードの証拠だけで強さが決まる() {
        Authentication local = local(1L, "tenant-a");
        assertThat(resolver.resolve(local, new MockHttpSession()).level()).isEqualTo(Level.NONE);
        for (Object value : new Object[]{Boolean.TRUE, "TOTP", evidence(2L, "tenant-a", MfaEvidenceMethod.TOTP),
                evidence(1L, "tenant-b", MfaEvidenceMethod.TOTP)}) {
            assertThat(resolver.resolve(local, session(value)).level()).as("%s", value).isEqualTo(Level.NONE);
            assertThat(resolver.localEvidence(local, session(value))).as("%s", value).isNull();
        }
        AuthenticationAssurance totp = resolver.resolve(local, session(evidence(1L, "tenant-a", MfaEvidenceMethod.TOTP)));
        assertThat(totp).isEqualTo(new AuthenticationAssurance(Level.LOCAL_TOTP, NOW, false, false));
        assertThat(totp.localSecondFactorCompleted()).isTrue();
        AuthenticationAssurance recovery = resolver.resolve(local,
                session(evidence(1L, "tenant-a", MfaEvidenceMethod.RECOVERY_CODE)));
        assertThat(recovery.level()).isEqualTo(Level.LOCAL_RECOVERY_CODE);
        assertThat(recovery.localSecondFactorCompleted()).isTrue();
        assertThat(recovery.totpProvedWithin(Duration.ofMinutes(15), NOW)).isFalse();
        // #1527: 覚えた端末で省略した session は、第二要素の済んだ login だが、6桁を確かめた session ではない
        AuthenticationAssurance remembered = resolver.resolve(local,
                session(evidence(1L, "tenant-a", MfaEvidenceMethod.REMEMBERED_DEVICE)));
        assertThat(remembered.level()).isEqualTo(Level.LOCAL_REMEMBERED_DEVICE);
        assertThat(remembered.localSecondFactorCompleted()).isTrue();
        assertThat(remembered.totpProvedWithin(Duration.ofMinutes(15), NOW)).isFalse();
    }

    @Test
    void OIDCの主体はIdPの保証だけで決まりlocalの証拠を足さない() {
        MockHttpSession withTotp = session(evidence(1L, "tenant-a", MfaEvidenceMethod.TOTP));
        assertThat(resolver.resolve(oidc(1L, "tenant-a", true), new MockHttpSession()))
                .isEqualTo(new AuthenticationAssurance(Level.IDP_MFA, NOW.minusSeconds(30), false, false));
        assertThat(resolver.resolve(oidc(1L, "tenant-a", true), withTotp).level()).isEqualTo(Level.IDP_MFA);
        assertThat(resolver.resolve(oidc(1L, "tenant-a", false), withTotp).level())
                .as("保証の無い OIDC の login を、TOTP の証拠で強くしない").isEqualTo(Level.NONE);
        assertThat(resolver.resolve(oidc(1L, "tenant-a", true), withTotp).localSecondFactorCompleted())
                .as("IdP の保証を local の第二要素に数えない").isFalse();
        assertThat(resolver.localEvidence(oidc(1L, "tenant-a", true), withTotp)).isNotNull();
        assertThat(resolver.localEvidence(oidc(2L, "tenant-a", true), withTotp)).isNull();
    }

    @Test
    void 認証やsessionが無い_破棄済み_利用者やtenantの分からない主体は強さ無し() {
        MockHttpSession valid = session(evidence(1L, "tenant-a", MfaEvidenceMethod.TOTP));
        assertThat(resolver.resolve(null, valid).level()).isEqualTo(Level.NONE);
        assertThat(resolver.resolve(local(1L, "tenant-a"), null).level()).isEqualTo(Level.NONE);
        assertThat(resolver.resolve(oidc(1L, "tenant-a", true), null).level()).isEqualTo(Level.NONE);
        assertThat(resolver.resolve(new AnonymousAuthenticationToken("k", "anonymous", ADMIN), valid).level())
                .isEqualTo(Level.NONE);
        assertThat(resolver.resolve(UsernamePasswordAuthenticationToken.authenticated("admin", null, ADMIN), valid).level())
                .isEqualTo(Level.NONE);
        assertThat(resolver.resolve(local(1L, null), valid).level()).isEqualTo(Level.NONE);
        assertThat(resolver.resolve(local(null, "tenant-a"), valid).level()).isEqualTo(Level.NONE);
        assertThat(resolver.resolve(UsernamePasswordAuthenticationToken.unauthenticated(
                local(1L, "tenant-a").getPrincipal(), null), valid).level()).isEqualTo(Level.NONE);
        // 対照: 同じ session で、本人の認証なら認める
        assertThat(resolver.resolve(local(1L, "tenant-a"), valid).level()).isEqualTo(Level.LOCAL_TOTP);
        valid.invalidate();
        assertThat(resolver.resolve(local(1L, "tenant-a"), valid).level()).isEqualTo(Level.NONE);
        assertThat(resolver.localEvidence(local(1L, "tenant-a"), valid)).isNull();
    }

    @Test
    void 緊急の口座とbootstrapのsessionを区別できる() {
        MockHttpSession breakGlass = session(evidence(1L, "tenant-a", MfaEvidenceMethod.TOTP));
        breakGlass.setAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE, 9L);
        assertThat(resolver.resolve(local(1L, "tenant-a"), breakGlass).breakGlass()).isTrue();
        assertThat(resolver.resolve(local(1L, "tenant-a"), breakGlass).bootstrap()).isFalse();
        MockHttpSession bootstrap = new MockHttpSession();
        bootstrap.setAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE, Boolean.TRUE);
        assertThat(resolver.resolve(local(1L, "tenant-a"), bootstrap).bootstrap()).isTrue();
        assertThat(resolver.resolve(local(1L, "tenant-a"), bootstrap).level()).isEqualTo(Level.NONE);
    }

    @Test
    void 確かめた時刻の窓は過ぎた証拠と未来の証拠を数えない() {
        AuthenticationAssurance totp = new AuthenticationAssurance(Level.LOCAL_TOTP, NOW, false, false);
        Duration window = Duration.ofMinutes(15);
        assertThat(totp.totpProvedWithin(window, NOW)).isTrue();
        assertThat(totp.totpProvedWithin(window, NOW.plus(window))).isTrue();
        assertThat(totp.totpProvedWithin(window, NOW.plus(window).plusMillis(1))).isFalse();
        assertThat(totp.totpProvedWithin(window, NOW.minusMillis(1))).isFalse();
        assertThat(new AuthenticationAssurance(Level.LOCAL_TOTP, null, false, false).totpProvedWithin(window, NOW)).isFalse();
    }

    private static MockHttpSession session(Object evidence) {
        MockHttpSession session = new MockHttpSession();
        session.setAttribute(MfaSessionEvidence.SESSION_ATTRIBUTE, evidence);
        return session;
    }

    private static MfaSessionEvidence evidence(Long userId, String tenantId, MfaEvidenceMethod method) {
        return new MfaSessionEvidence(userId, tenantId, method, NOW);
    }

    private static Authentication local(Long userId, String tenantId) {
        return UsernamePasswordAuthenticationToken.authenticated(new LoginUser(user(userId), ADMIN, tenantId), null, ADMIN);
    }

    private static Authentication oidc(Long userId, String tenantId, boolean mfaAssured) {
        SysUser user = user(userId);
        user.setTenantId(tenantId);
        OidcIdToken idToken = OidcIdToken.withTokenValue("t").subject("s").issuer("https://idp.invalid/t")
                .issuedAt(NOW.minusSeconds(30)).expiresAt(NOW.plusSeconds(300)).build();
        OidcLoginUser principal = new OidcLoginUser(user, new DefaultOidcUser(ADMIN, idToken), ADMIN, mfaAssured);
        return new OAuth2AuthenticationToken(principal, ADMIN, "oidc");
    }

    private static SysUser user(Long userId) {
        SysUser user = new SysUser();
        user.setId(userId);
        user.setUsername("someone");
        return user;
    }
}
