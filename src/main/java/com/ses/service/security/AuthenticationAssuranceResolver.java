package com.ses.service.security;

import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;

/**
 * 主体と session から認証の強さを返す唯一の部品（ENT-AUTH-D A1）。本人（user id・tenant）に結び付いた証拠だけを認める。
 *
 * <ul>
 *   <li>認証が無い・匿名・{@code LoginUser} でない・user id や tenant の無い主体、session が無い・破棄済みなら、強さは無し。</li>
 *   <li>OIDC の主体は {@code OidcLoginUser.isMfaAssured} だけで決まる（local の TOTP の証拠は足さない）。</li>
 *   <li>local の主体は session の {@link MfaSessionEvidence} だけで決まる（IdP の保証は足さない）。</li>
 * </ul>
 */
public interface AuthenticationAssuranceResolver {

    AuthenticationAssurance resolve(Authentication authentication, HttpSession session);

    /**
     * この session で本人が第二要素（TOTP・回復コード）を確かめた証拠（無ければ null）。OIDC の主体でも、bootstrap の間の TOTP の登録を
     * 本人が確かめたかを判定するために返す（{@link #resolve} の強さは変えない）。
     */
    MfaSessionEvidence localEvidence(Authentication authentication, HttpSession session);
}
