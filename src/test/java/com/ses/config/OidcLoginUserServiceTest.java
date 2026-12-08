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
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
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
        when(sysUserMapper.selectByIdAndTenant(99L, "tenant-a")).thenReturn(user);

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

    /** ENT-AUTH-F2: 管理者が解除した登録では入れない。主体は照合に使った登録を持ち、session の登録がもう一度確かめる。 */
    @Test
    void 解除済みのbindingはOIDCログインを拒否し承認済みの主体は照合した登録を持つ() {
        OidcUser oidcUser = oidcUser("subject-1", provider.getIssuerUri());
        UserExternalIdentity link = link(99L, 10L);
        link.setId(7L);
        link.setReviewStatus("REVOKED");
        when(delegate.loadUser(request)).thenReturn(oidcUser);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link);

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));
        assertEquals("oidc_identity_revoked", exception.getError().getErrorCode());

        link.setReviewStatus("APPROVED");
        when(sysUserMapper.selectByIdAndTenant(99L, "tenant-a")).thenReturn(user(99L, "alice", "営業"));
        OidcLoginUser result = (OidcLoginUser) service().loadUser(request);
        assertEquals(7L, result.getExternalIdentityId());
    }

    /** review P2-1: 登録が指す利用者が接続先と別の tenant にいれば、その利用者として入れない（利用者は tenant を付けて読む）。 */
    @Test
    void 登録の利用者が接続先と別のtenantにいればOIDCログインを拒否する() {
        OidcUser oidcUser = oidcUser("subject-1", provider.getIssuerUri());
        UserExternalIdentity link = link(55L, 10L);
        when(delegate.loadUser(request)).thenReturn(oidcUser);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link);
        when(sysUserMapper.selectByIdAndTenant(55L, "tenant-a")).thenReturn(null);
        lenient().when(sysUserMapper.selectById(55L)).thenReturn(user(55L, "other-tenant", "管理者"));

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));

        assertEquals("oidc_user_inactive", exception.getError().getErrorCode());
        verify(sysUserMapper, never()).selectById(55L);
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
        when(sysUserMapper.selectByIdAndTenant(1L, "tenant-a")).thenReturn(user);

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
        when(sysUserMapper.selectByIdAndTenant(99L, "tenant-a")).thenReturn(user(99L, "alice", "営業"));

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
        when(sysUserMapper.selectByIdAndTenant(99L, "tenant-a")).thenReturn(user(99L, "alice", "営業"));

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
        when(sysUserMapper.selectByIdAndTenant(99L, "tenant-a")).thenReturn(user(99L, "alice", "営業"));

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

    /**
     * review rb-recheck-fix-code P3-2: amr・acr の claim の形が異常で読めない時は「保証なし」として扱う。保証を要求する設定（prod は必須）
     * では認証の失敗（500 にしない）、要求しない設定では「保証なし」の主体になる。
     */
    @Test
    void amrのclaimが読めない形なら例外にせず保証なしとして扱う() {
        // 読むと例外になる形。Spring Security 6.5 では {@code "amr": null} も読むと例外だったが、7 は null を「無い」として
        // null を返す（下の nullAmr）。文字列にできない値は 7 でも変換の中で例外になる（ENT-BOOT42）。
        Object unreadable = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("claim を文字列にできない");
            }
        };
        Map<String, Object> unreadableAmr = new java.util.HashMap<>();
        unreadableAmr.put("amr", unreadable);
        OidcUser broken = oidcUser("subject-1", provider.getIssuerUri(), unreadableAmr);
        assertThrows(RuntimeException.class, () -> broken.getClaimAsStringList("amr"), "前提: 読むと例外になる形");
        Map<String, Object> nullAmr = new java.util.HashMap<>();
        nullAmr.put("amr", null);
        OidcUser nullUser = oidcUser("subject-1", provider.getIssuerUri(), nullAmr);
        assertNull(nullUser.getClaimAsStringList("amr"), "前提: UserInfo の \"amr\": null は無いものとして読める");

        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link(99L, 10L));
        when(sysUserMapper.selectByIdAndTenant(99L, "tenant-a")).thenReturn(user(99L, "alice", "営業"));
        properties.setEnabled(true);
        for (OidcUser user : List.of(broken, nullUser)) {
            when(delegate.loadUser(request)).thenReturn(user);
            properties.setRequireMfaAssurance(true);
            OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                    () -> service().loadUser(request));
            assertEquals("oidc_mfa_assurance_missing", exception.getError().getErrorCode());

            properties.setRequireMfaAssurance(false);
            assertFalse(((OidcLoginUser) service().loadUser(request)).isMfaAssured());
        }
    }

    /**
     * review rb-recheck-fix2-code P3-2: 読めない claim はその claim だけを「無い」として扱い、もう片方を見る。amr が読めない形（UserInfo の
     * {@code "amr": null} 等）でも acr が許可値に一致すれば保証あり、一致しない・acr も読めないなら保証なし。acr だけが読めない時も amr で
     * 保証を示せる。
     */
    @Test
    void 読めないclaimはその片方だけを無いものとして扱いもう片方で保証を判定する() {
        properties.setEnabled(true);
        properties.setRequireMfaAssurance(true);
        properties.setAcceptedMfaAcr(new java.util.LinkedHashSet<>(List.of("urn:example:acr:mfa")));
        Object unreadable = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("claim を文字列にできない");
            }
        };
        assertThrows(RuntimeException.class, () -> claimUser(null, unreadable).getClaimAsString("acr"),
                "前提: 読むと例外になる形");

        // amr・acr のどちらかが読めても許可値に一致しなければ、または両方が読めなければ、保証なし
        for (OidcUser refused : List.of(claimUser(null, "urn:example:acr:pwd"), claimUser(null, unreadable),
                claimUser(List.of("pwd"), unreadable))) {
            when(delegate.loadUser(request)).thenReturn(refused);
            OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                    () -> service().loadUser(request));
            assertEquals("oidc_mfa_assurance_missing", exception.getError().getErrorCode());
        }

        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link(99L, 10L));
        when(sysUserMapper.selectByIdAndTenant(99L, "tenant-a")).thenReturn(user(99L, "alice", "営業"));
        for (OidcUser accepted : List.of(claimUser(null, "urn:example:acr:mfa"), claimUser(List.of("mfa"), unreadable))) {
            when(delegate.loadUser(request)).thenReturn(accepted);
            assertTrue(((OidcLoginUser) service().loadUser(request)).isMfaAssured());
        }
    }

    /** amr・acr の claim を必ず持つ（値が null でも名前は有る）主体。 */
    private OidcUser claimUser(Object amr, Object acr) {
        Map<String, Object> claims = new java.util.HashMap<>();
        claims.put("amr", amr);
        claims.put("acr", acr);
        return oidcUser("subject-1", provider.getIssuerUri(), claims);
    }

    /** 許可値に空の値が混ざっても（{@code OIDC_ACCEPTED_MFA_AMR=mfa,} 等）、空の amr を保証と数えない。 */
    @Test
    void 許可値に空の値が混ざっても空のamrは保証にならない() {
        properties.setEnabled(true);
        properties.setRequireMfaAssurance(true);
        properties.setAcceptedMfaAmr(new java.util.LinkedHashSet<>(List.of("mfa", "")));
        when(delegate.loadUser(request))
                .thenReturn(oidcUser("subject-1", provider.getIssuerUri(), Map.of("amr", List.of("pwd", ""))));

        OAuth2AuthenticationException exception = assertThrows(OAuth2AuthenticationException.class,
                () -> service().loadUser(request));

        assertEquals("oidc_mfa_assurance_missing", exception.getError().getErrorCode());
    }

    /**
     * review rb-recheck-fix-code P3-1: 判定が読むのは ID token と UserInfo を合わせた claim（同じ名前は ID token の値が優先する）。
     * 注釈の記述がこの事実からずれないように固定する。
     */
    @Test
    void MFAの保証はID_tokenとUserInfoを合わせたclaimで判定し同じ名前はID_tokenの値が優先する() {
        properties.setEnabled(true);
        properties.setRequireMfaAssurance(false);
        when(externalIdentityMapper.selectByTenantProviderAndSubject("tenant-a", 10L, "subject-1"))
                .thenReturn(link(99L, 10L));
        when(sysUserMapper.selectByIdAndTenant(99L, "tenant-a")).thenReturn(user(99L, "alice", "営業"));

        when(delegate.loadUser(request)).thenReturn(oidcUser(Map.of(), Map.of("amr", List.of("pwd", "otp"))));
        assertTrue(((OidcLoginUser) service().loadUser(request)).isMfaAssured());

        when(delegate.loadUser(request))
                .thenReturn(oidcUser(Map.of("amr", List.of("pwd")), Map.of("amr", List.of("pwd", "otp"))));
        assertFalse(((OidcLoginUser) service().loadUser(request)).isMfaAssured());
    }

    /** ID token と UserInfo の両方の claim から作った実物の主体（本番の registration は userinfo endpoint を持つ）。 */
    private OidcUser oidcUser(Map<String, Object> idTokenClaims, Map<String, Object> userInfoClaims) {
        Map<String, Object> idClaims = new java.util.LinkedHashMap<>(idTokenClaims);
        idClaims.put("iss", provider.getIssuerUri());
        idClaims.put("sub", "subject-1");
        Map<String, Object> infoClaims = new java.util.LinkedHashMap<>(userInfoClaims);
        infoClaims.put("sub", "subject-1");
        Instant issuedAt = Instant.now().minusSeconds(1);
        return new org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser(List.of(),
                new OidcIdToken("id-token", issuedAt, issuedAt.plusSeconds(300), idClaims),
                new org.springframework.security.oauth2.core.oidc.OidcUserInfo(infoClaims));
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
     * mock では strict stub の引数違いになる。UserInfo の claim も読むことは MFAの保証はID_tokenとUserInfoを… の case が確かめる）。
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
