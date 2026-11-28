package com.ses.config;

import com.ses.common.util.SecurityUtils;
import com.ses.entity.IdentityProvider;
import com.ses.entity.SysUser;
import com.ses.entity.UserExternalIdentity;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserExternalIdentityMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.client.ResourceAccessException;

import java.time.Instant;
import java.util.Map;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class OidcLoginUserServiceTest {

    @Mock
    private SysUserMapper sysUserMapper;
    @Mock
    private IdentityProviderMapper identityProviderMapper;
    @Mock
    private UserExternalIdentityMapper externalIdentityMapper;
    @Mock
    private org.springframework.security.oauth2.client.userinfo.OAuth2UserService<OidcUserRequest, OidcUser> delegate;

    private OidcSecurityProperties properties;
    private IdentityProvider provider;
    private OidcUserRequest request;

    @BeforeEach
    void setUp() {
        properties = new OidcSecurityProperties();
        properties.setTenantId("tenant-a");
        provider = new IdentityProvider();
        provider.setId(10L);
        provider.setTenantId("tenant-a");
        provider.setProviderType("OIDC");
        provider.setIssuerUri("https://issuer.example.test");
        provider.setEnabled(1);
        request = new OidcUserRequest(clientRegistration(), accessToken(), idToken());
        when(identityProviderMapper.selectEnabledByTenantAndIssuer("tenant-a", provider.getIssuerUri()))
                .thenReturn(provider);
    }

    @Test
    void knownSubjectは内部ユーザーと既存roleへ解決される() {
        OidcUser oidcUser = oidcUser("subject-1", provider.getIssuerUri());
        UserExternalIdentity link = link(99L, 10L);
        SysUser user = user(99L, "alice", "営業");
        when(delegate.loadUser(request)).thenReturn(oidcUser);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link);
        when(sysUserMapper.selectById(99L)).thenReturn(user);

        OidcLoginUser result = (OidcLoginUser) service().loadUser(request);

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(result, null, result.getAuthorities()));
        try {
            assertEquals(99L, SecurityUtils.currentUserId());
            assertEquals("alice", SecurityUtils.currentUsername());
            assertEquals("営業", SecurityUtils.currentRole());
        } finally {
            SecurityContextHolder.clearContext();
        }

        assertEquals(99L, result.getSysUser().getId());
        assertEquals("alice", result.getName());
        assertEquals("ROLE_営業", result.getAuthorities().iterator().next().getAuthority());
        // amr・acr の無い login は IdP の MFA の保証を持たない
        assertFalse(result.isMfaAssured());
    }

    @Test
    void 隔離中の管理者bindingはOIDCログインを拒否する() {
        OidcUser oidcUser = oidcUser("subject-admin", provider.getIssuerUri());
        UserExternalIdentity link = link(1L, 10L);
        link.setSubject("subject-admin");
        link.setReviewStatus("QUARANTINED");
        when(delegate.loadUser(request)).thenReturn(oidcUser);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-admin"))
                .thenReturn(link);

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));

        assertEquals("oidc_identity_pending_review", exception.getError().getErrorCode());
    }

    @Test
    void 再承認済みの管理者bindingだけが管理者roleへ解決される() {
        OidcUser oidcUser = oidcUser("subject-admin", provider.getIssuerUri());
        UserExternalIdentity link = link(1L, 10L);
        link.setSubject("subject-admin");
        link.setReviewStatus("APPROVED");
        SysUser user = user(1L, "admin", "管理者");
        when(delegate.loadUser(request)).thenReturn(oidcUser);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-admin"))
                .thenReturn(link);
        when(sysUserMapper.selectById(1L)).thenReturn(user);

        OidcLoginUser result = (OidcLoginUser) service().loadUser(request);

        assertEquals(1L, result.getSysUser().getId());
        assertEquals("管理者", result.getSysUser().getRole());
        assertEquals("ROLE_管理者", result.getAuthorities().iterator().next().getAuthority());
    }

    @Test
    void unknownSubjectはemailが一致しても自動linkしない() {
        OidcUser oidcUser = oidcUser("unknown", provider.getIssuerUri());
        when(delegate.loadUser(request)).thenReturn(oidcUser);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "unknown"))
                .thenReturn(null);

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));

        assertEquals("oidc_identity_not_linked", exception.getError().getErrorCode());
    }

    @Test
    void issuer不一致はprovider解決前に拒否される() {
        when(identityProviderMapper.selectEnabledByTenantAndIssuer("tenant-a", provider.getIssuerUri()))
                .thenReturn(null);

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));

        assertEquals("oidc_provider_not_allowed", exception.getError().getErrorCode());
    }

    @Test
    void idpTimeoutは外部例外を漏らさず認証エラーへ変換する() {
        when(delegate.loadUser(request)).thenThrow(new ResourceAccessException("timeout"));

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));

        assertEquals("oidc_provider_unavailable", exception.getError().getErrorCode());
    }

    @Test
    void oidc有効時はMfaAssuranceClaim不足を拒否する() {
        properties.setEnabled(true);
        OidcUser oidcUser = mock(OidcUser.class);
        when(delegate.loadUser(request)).thenReturn(oidcUser);

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));

        assertEquals("oidc_mfa_assurance_missing", exception.getError().getErrorCode());
    }

    @Test
    void 許可済みMfaAmrは受理し主体はIdPのMFAの保証を持つ() {
        properties.setEnabled(true);
        OidcUser oidcUser = oidcUser("subject-1", provider.getIssuerUri(), Map.of("amr", List.of("pwd", "mfa")));
        when(delegate.loadUser(request)).thenReturn(oidcUser);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link(99L, 10L));
        when(sysUserMapper.selectById(99L)).thenReturn(user(99L, "alice", "営業"));

        OidcLoginUser result = (OidcLoginUser) service().loadUser(request);

        assertEquals(99L, result.getSysUser().getId());
        assertTrue(result.isMfaAssured());
    }

    @Test
    void 許可済みMfaAcrは受理し主体はIdPのMFAの保証を持つ() {
        properties.setEnabled(true);
        properties.setAcceptedMfaAcr(new java.util.LinkedHashSet<>(List.of("urn:example:acr:mfa")));
        OidcUser oidcUser = oidcUser("subject-1", provider.getIssuerUri(), Map.of("acr", "urn:example:acr:mfa"));
        when(delegate.loadUser(request)).thenReturn(oidcUser);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link(99L, 10L));
        when(sysUserMapper.selectById(99L)).thenReturn(user(99L, "alice", "営業"));

        OidcLoginUser result = (OidcLoginUser) service().loadUser(request);

        assertTrue(result.isMfaAssured());
    }

    /**
     * 独立再確認 A-P1-1: IdP の MFA の保証は、要求の有無に関わらず login の時に確かめて主体に持たせる（機能の開放の行為者の判定が見る）。
     * 保証を要求しない設定（prod 以外。prod は起動時検査が要求を必須にする）では保証の無い login も成立するが、主体は「保証なし」になる。
     */
    @Test
    void MFAの保証を要求しない設定で保証の無いloginは成立するが主体は保証なしになる() {
        properties.setEnabled(true);
        properties.setRequireMfaAssurance(false);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link(99L, 10L));
        when(sysUserMapper.selectById(99L)).thenReturn(user(99L, "alice", "営業"));

        when(delegate.loadUser(request))
                .thenReturn(oidcUser("subject-1", provider.getIssuerUri(), Map.of("amr", List.of("pwd"))));
        assertFalse(((OidcLoginUser) service().loadUser(request)).isMfaAssured());

        when(delegate.loadUser(request)).thenReturn(oidcUser("subject-1", provider.getIssuerUri()));
        assertFalse(((OidcLoginUser) service().loadUser(request)).isMfaAssured());

        // 要求しない設定でも、amr が許可値に一致した login は保証ありになる
        when(delegate.loadUser(request))
                .thenReturn(oidcUser("subject-1", provider.getIssuerUri(), Map.of("amr", List.of("pwd", "otp"))));
        assertTrue(((OidcLoginUser) service().loadUser(request)).isMfaAssured());
    }

    @Test
    void tokenIssuerClaim欠落は拒否する() {
        OidcUser oidcUser = mock(OidcUser.class);
        when(delegate.loadUser(request)).thenReturn(oidcUser);

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));

        assertEquals("oidc_issuer_mismatch", exception.getError().getErrorCode());
    }

    private OidcLoginUserService service() {
        return new OidcLoginUserService(sysUserMapper, identityProviderMapper,
                externalIdentityMapper, properties, delegate);
    }

    private OidcUser oidcUser(String subject, String issuer) {
        return oidcUser(subject, issuer, Map.of());
    }

    /**
     * ID token の claim から作った実物の主体（mock にしない: MFA の保証の判定は amr・acr の claim を常に読むため、iss だけを stub した
     * mock では strict stub の引数違いになる。実際の login でも claim は ID token から来る）。
     */
    private OidcUser oidcUser(String subject, String issuer, Map<String, Object> extraClaims) {
        Map<String, Object> claims = new java.util.LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("sub", subject);
        claims.putAll(extraClaims);
        Instant issuedAt = Instant.now().minusSeconds(1);
        return new org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser(List.of(),
                new OidcIdToken("id-token", issuedAt, issuedAt.plusSeconds(300), claims));
    }

    private UserExternalIdentity link(Long userId, Long providerId) {
        UserExternalIdentity link = new UserExternalIdentity();
        link.setTenantId("tenant-a");
        link.setUserId(userId);
        link.setProviderId(providerId);
        link.setSubject("subject-1");
        link.setReviewStatus("APPROVED");
        return link;
    }

    private SysUser user(Long id, String username, String role) {
        SysUser user = new SysUser();
        user.setId(id);
        user.setUsername(username);
        user.setRole(role);
        user.setStatus(1);
        return user;
    }

    private ClientRegistration clientRegistration() {
        return ClientRegistration.withRegistrationId("enterprise")
                .clientId("client-id")
                .clientSecret("secret")
                .authorizationUri("https://issuer.example.test/authorize")
                .tokenUri("https://issuer.example.test/token")
                .jwkSetUri("https://issuer.example.test/jwks")
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .issuerUri("https://issuer.example.test")
                .userNameAttributeName("sub")
                .build();
    }

    private OidcIdToken idToken() {
        Instant issuedAt = Instant.now().minusSeconds(1);
        return new OidcIdToken("id-token", issuedAt, issuedAt.plusSeconds(300),
                Map.of("iss", "https://issuer.example.test", "sub", "subject-1"));
    }

    private OAuth2AccessToken accessToken() {
        return new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "token",
                Instant.now().minusSeconds(1), Instant.now().plusSeconds(300));
    }
}
