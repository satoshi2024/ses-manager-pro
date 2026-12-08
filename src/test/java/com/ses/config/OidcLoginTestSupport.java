package com.ses.config;

import com.ses.entity.IdentityProvider;
import com.ses.entity.SysUser;
import com.ses.entity.UserExternalIdentity;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserExternalIdentityMapper;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 試験が OIDC の主体（{@link OidcLoginUser}）を、実際の login と同じ経路（{@link OidcLoginUserService#loadUser}）で作るための補助。
 *
 * <p>主体を {@code mock(OidcLoginUser.class)} や構築子で直接作ると、IdP の MFA の保証（{@link OidcLoginUser#isMfaAssured}）を
 * 試験が好きに決められ、login の実際の成立ち（claim の amr／acr を設定の許可値と照合する）から外れる。独立再確認 A-P1-1 は、
 * 単体試験が session に local の MFA の印を手で立てていたために、prod で誰も行為者になれない欠陥を見逃した。行為者の判定の試験は
 * ここを通して主体を作る。
 *
 * <p>実物でない部分: IdP との往復（認可の redirect・code と token の交換・ID token の署名の検証）は行わない。client registration に
 * userinfo endpoint を置かないため、{@link OidcUserService} は ID token の claim だけから主体を作り、外部へ通信しない（本番の
 * registration は userinfo endpoint を持ち、主体の claim は ID token と UserInfo を合わせたものになる）。
 */
public final class OidcLoginTestSupport {

    public static final String REGISTRATION_ID = "enterprise";

    private OidcLoginTestSupport() {
    }

    /** userinfo endpoint を持たない client registration（外部へ通信しない）。 */
    public static ClientRegistration registrationWithoutUserInfo(String issuer) {
        return ClientRegistration.withRegistrationId(REGISTRATION_ID)
                .clientId("synthetic-test-client")
                .clientSecret("synthetic-test-secret")
                .authorizationUri(issuer + "/authorize")
                .tokenUri(issuer + "/token")
                .jwkSetUri(issuer + "/jwks")
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid")
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .issuerUri(issuer)
                .userNameAttributeName("sub")
                .build();
    }

    /**
     * ID token の claim を指定した login の要求。{@code extraClaims} に {@code amr}（文字列の list）・{@code acr}（文字列）を渡して
     * IdP の MFA の保証の有無を表す。
     */
    public static OidcUserRequest userRequest(String issuer, String subject, Map<String, Object> extraClaims) {
        Instant issuedAt = Instant.now().minusSeconds(1);
        Instant expiresAt = issuedAt.plusSeconds(300);
        Map<String, Object> claims = new LinkedHashMap<>();
        claims.put("iss", issuer);
        claims.put("sub", subject);
        if (extraClaims != null) {
            claims.putAll(extraClaims);
        }
        OAuth2AccessToken accessToken = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER,
                "synthetic-access-token", issuedAt, expiresAt, Set.of("openid"));
        return new OidcUserRequest(registrationWithoutUserInfo(issuer), accessToken,
                new OidcIdToken("synthetic-id-token", issuedAt, expiresAt, claims));
    }

    /** OIDC の login が成立した後の認証（実際の {@code oauth2Login} が session に置くものと同じ型）。 */
    public static OAuth2AuthenticationToken authentication(OidcLoginUser principal) {
        return new OAuth2AuthenticationToken(principal, principal.getAuthorities(), REGISTRATION_ID);
    }

    /**
     * Spring context の無い単体試験用: provider・外部 identity・利用者の照会だけを置き換えた実際の {@link OidcLoginUserService} と
     * 実際の {@link OidcUserService} で login した主体を返す。login が拒否されれば {@code OAuth2AuthenticationException} を投げる。
     *
     * @param user       紐付け済みの内部利用者（{@code id}・{@code status=1} が要る）
     * @param properties OIDC の設定（{@code tenantId}・{@code requireMfaAssurance}・許可する amr／acr を見る）
     */
    public static OidcLoginUser login(SysUser user, OidcSecurityProperties properties, Map<String, Object> extraClaims) {
        String issuer = "https://idp.invalid/oidc-login-test-support";
        String subject = "subject-" + user.getId();
        long providerId = 10L;

        IdentityProvider provider = new IdentityProvider();
        provider.setId(providerId);
        provider.setTenantId(properties.getTenantId());
        provider.setProviderType("OIDC");
        provider.setIssuerUri(issuer);
        provider.setEnabled(1);
        IdentityProviderMapper identityProviderMapper = mock(IdentityProviderMapper.class);
        when(identityProviderMapper.selectEnabledByTenantAndIssuer(properties.getTenantId(), issuer)).thenReturn(provider);

        UserExternalIdentity link = new UserExternalIdentity();
        link.setTenantId(properties.getTenantId());
        link.setUserId(user.getId());
        link.setProviderId(providerId);
        link.setSubject(subject);
        link.setReviewStatus("APPROVED");
        UserExternalIdentityMapper externalIdentityMapper = mock(UserExternalIdentityMapper.class);
        when(externalIdentityMapper.selectByTenantProviderAndSubject(properties.getTenantId(), providerId, subject))
                .thenReturn(link);

        SysUserMapper sysUserMapper = mock(SysUserMapper.class);
        when(sysUserMapper.selectByIdAndTenant(user.getId(), properties.getTenantId())).thenReturn(user);

        OidcLoginUserService service = new OidcLoginUserService(sysUserMapper, identityProviderMapper,
                externalIdentityMapper, properties, new OidcUserService());
        return (OidcLoginUser) service.loadUser(userRequest(issuer, subject, extraClaims));
    }
}
