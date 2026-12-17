package com.ses.config;

import com.ses.entity.IdentityProvider;
import com.ses.entity.SysUser;
import com.ses.entity.UserExternalIdentity;
import com.ses.mapper.IdentityProviderMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserExternalIdentityMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.client.userinfo.OAuth2UserService;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Collections;
import java.util.function.BooleanSupplier;

/**
 * OIDC login時のprovider検証、subject解決、内部role付与を行う。
 * emailだけではlinkせず、明示的に登録済みの外部identityだけを許可する。
 */
@Slf4j
@Service
public class OidcLoginUserService implements OAuth2UserService<OidcUserRequest, OidcUser> {

    private final SysUserMapper sysUserMapper;
    private final IdentityProviderMapper identityProviderMapper;
    private final UserExternalIdentityMapper externalIdentityMapper;
    private final OidcSecurityProperties properties;
    private final OAuth2UserService<OidcUserRequest, OidcUser> delegate;

    @Autowired
    public OidcLoginUserService(SysUserMapper sysUserMapper,
                                IdentityProviderMapper identityProviderMapper,
                                UserExternalIdentityMapper externalIdentityMapper,
                                OidcSecurityProperties properties) {
        this(sysUserMapper, identityProviderMapper, externalIdentityMapper, properties, new OidcUserService());
    }

    OidcLoginUserService(SysUserMapper sysUserMapper,
                         IdentityProviderMapper identityProviderMapper,
                         UserExternalIdentityMapper externalIdentityMapper,
                         OidcSecurityProperties properties,
                         OAuth2UserService<OidcUserRequest, OidcUser> delegate) {
        this.sysUserMapper = sysUserMapper;
        this.identityProviderMapper = identityProviderMapper;
        this.externalIdentityMapper = externalIdentityMapper;
        this.properties = properties;
        this.delegate = delegate;
    }

    @Override
    public OidcUser loadUser(OidcUserRequest userRequest) throws OAuth2AuthenticationException {
        String issuer = userRequest.getClientRegistration().getProviderDetails().getIssuerUri();
        IdentityProvider provider = identityProviderMapper.selectEnabledByTenantAndIssuer(
                properties.getTenantId(), issuer);
        if (provider == null || provider.getEnabled() == null || provider.getEnabled() != 1
                || !"OIDC".equalsIgnoreCase(provider.getProviderType())) {
            throw authError("oidc_provider_not_allowed", "許可されていないOIDC providerです");
        }

        OidcUser oidcUser;
        try {
            oidcUser = delegate.loadUser(userRequest);
        } catch (OAuth2AuthenticationException e) {
            throw e;
        } catch (RuntimeException e) {
            // issuer停止・timeout等を外部例外のまま画面へ漏らさず、認証失敗へ統一する。
            throw new OAuth2AuthenticationException(
                    new OAuth2Error("oidc_provider_unavailable"), "OIDC providerへ接続できません", e);
        }

        // IdP の MFA の保証（amr／acr の claim）は要求の有無に関わらず確かめ、結果を主体に持たせる。権限の高い操作の
        // session の判定（PrivilegedSessionPolicy）がこの値を見る。local の TOTP の検証済みの印は OIDC の login では立たない
        boolean mfaAssured = hasMfaAssurance(oidcUser);
        if (properties.isEnabled() && properties.isRequireMfaAssurance() && !mfaAssured) {
            throw authError("oidc_mfa_assurance_missing", "IdPのMFA assuranceが確認できません");
        }
        String tokenIssuer = oidcUser.getClaimAsString("iss");
        if (!StringUtils.hasText(tokenIssuer) || !issuer.equals(tokenIssuer)) {
            throw authError("oidc_issuer_mismatch", "OIDC issuerが登録内容と一致しません");
        }
        String subject = oidcUser.getSubject();
        if (!StringUtils.hasText(subject)) {
            throw authError("oidc_subject_missing", "OIDC subjectがありません");
        }

        UserExternalIdentity link = externalIdentityMapper.selectByTenantProviderAndSubject(
                provider.getTenantId(), provider.getId(), subject);
        if (link == null || link.getUserId() == null) {
            throw authError("oidc_identity_not_linked", "この外部アカウントは管理者承認が必要です");
        }
        if ("REVOKED".equals(link.getReviewStatus())) {
            // 管理者が登録を解除した（ENT-AUTH-F2）。APPROVED 以外は全て拒否する
            throw authError("oidc_identity_revoked", "この外部アカウントの登録は解除されています");
        }
        if (!"APPROVED".equals(link.getReviewStatus())) {
            throw authError("oidc_identity_pending_review",
                    "この外部アカウントは隔離中です。管理者の再承認が必要です");
        }
        if (!provider.getId().equals(link.getProviderId())) {
            throw authError("oidc_provider_mismatch", "OIDC providerの紐付けが一致しません");
        }

        // 登録の利用者は、接続先と同じ tenant の利用者だけ（別 tenant の利用者に紐付いた登録では入れない。review P2-1）。lock は取らない
        // （session の登録が、利用者行 → 登録の行の順で lock して確かめ直す）
        SysUser user = sysUserMapper.selectByIdAndTenant(link.getUserId(), provider.getTenantId());
        if (user == null || user.getStatus() == null || user.getStatus() != 1) {
            throw authError("oidc_user_inactive", "内部ユーザーが無効か、接続先のtenantにありません");
        }

        SimpleGrantedAuthority authority = new SimpleGrantedAuthority("ROLE_" + user.getRole());
        return new OidcLoginUser(user, oidcUser, Collections.singletonList(authority), mfaAssured, link.getId());
    }

    /**
     * IdP の MFA の保証があるか（{@code amr} のどれか、または {@code acr} が設定の許可値に一致）。読む claim は
     * {@link OidcUser#getClaims()}、つまり ID token と UserInfo を合わせたもの（{@code DefaultOidcUser}。同じ名前は ID token の値が
     * 優先し、ID token に無い名前は UserInfo の値になる）で、ID token だけではない。どちらも同じ IdP から TLS で受け取り、信頼の境界は
     * 同じ。
     *
     * <p>claim の形が異常で読めない時（文字列にできない値等。Spring Security の変換が例外を投げる。{@code "amr": null} は Spring Security 7
     * から例外でなく null として読める）は、その claim だけを「無い」として
     * 扱い、もう片方を見る（UserInfo が {@code "amr": null} を返す IdP でも、{@code acr} で保証を示せるように）。どちらも読めない・一致
     * しない時は「保証なし」で、保証を要求する設定（prod は必須）では認証の失敗になり、例外のまま 500 にしない（fail-closed）。
     */
    private boolean hasMfaAssurance(OidcUser oidcUser) {
        return acceptedOrAbsent("amr", () -> acceptedAmr(oidcUser)) || acceptedOrAbsent("acr", () -> acceptedAcr(oidcUser));
    }

    private static boolean acceptedOrAbsent(String claim, BooleanSupplier check) {
        try {
            return check.getAsBoolean();
        } catch (RuntimeException e) {
            // claim の値は log に出さない
            log.warn("OIDC の {} の claim を読めないため、無いものとして扱います: {}", claim, e.getClass().getSimpleName());
            return false;
        }
    }

    private boolean acceptedAmr(OidcUser oidcUser) {
        java.util.List<String> amr = oidcUser.getClaimAsStringList("amr");
        return amr != null && properties.getAcceptedMfaAmr() != null
                && amr.stream().anyMatch(value -> StringUtils.hasText(value)
                        && properties.getAcceptedMfaAmr().contains(value));
    }

    private boolean acceptedAcr(OidcUser oidcUser) {
        String acr = oidcUser.getClaimAsString("acr");
        return StringUtils.hasText(acr) && properties.getAcceptedMfaAcr() != null
                && properties.getAcceptedMfaAcr().contains(acr);
    }

    private OAuth2AuthenticationException authError(String code, String message) {
        return new OAuth2AuthenticationException(new OAuth2Error(code), message);
    }
}
