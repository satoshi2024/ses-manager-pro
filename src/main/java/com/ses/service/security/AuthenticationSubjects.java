package com.ses.service.security;

import com.ses.config.LoginUser;
import com.ses.config.OidcLoginUser;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.util.StringUtils;

/** 認証の主体の種別の判定（session を見ない。ENT-AUTH-D A1）。 */
public final class AuthenticationSubjects {

    private AuthenticationSubjects() {
    }

    /** 認証済み（匿名でない）か。 */
    public static boolean isAuthenticated(Authentication authentication) {
        return authentication != null && authentication.isAuthenticated()
                && !(authentication instanceof AnonymousAuthenticationToken);
    }

    /** OIDC（外部の IdP）で認証した主体か。 */
    public static boolean isFederated(Authentication authentication) {
        return authentication instanceof OAuth2AuthenticationToken
                || authentication != null && (authentication.getPrincipal() instanceof OidcLoginUser
                || authentication.getPrincipal() instanceof OAuth2User);
    }

    /** user id と tenant を持つ認証済みの {@link LoginUser}（それ以外は null）。 */
    public static LoginUser loginUser(Authentication authentication) {
        return isAuthenticated(authentication) && authentication.getPrincipal() instanceof LoginUser principal
                && principal.getSysUser() != null && principal.getSysUser().getId() != null
                && StringUtils.hasText(principal.getTenantId()) ? principal : null;
    }

    /** {@link #loginUser} の user id（無ければ null）。 */
    public static Long userId(Authentication authentication) {
        LoginUser principal = loginUser(authentication);
        return principal == null ? null : principal.getSysUser().getId();
    }
}
