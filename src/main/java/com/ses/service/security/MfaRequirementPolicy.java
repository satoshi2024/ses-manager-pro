package com.ses.service.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;

/**
 * 「この主体に local の TOTP（第二要素）が必須か」を決める唯一の部品（ENT-AUTH-D A2）。今は緊急の口座（break-glass）と本番初回の
 * bootstrap だけで、一般の local の利用者を必須にする時はここだけを変える。
 *
 * <p>判定は主体だけで行い、session の印に依らない（印の無い瞬間に「必須でない」と判定しないため。A3 review N2）。OIDC の主体には
 * 要求しない（IdP の保証で判定する）。</p>
 */
public interface MfaRequirementPolicy {

    enum Requirement {
        /** 必須でない。 */
        NONE,
        /** 必須。初回のパスワードの変更より先に済ませる（緊急の口座）。 */
        BEFORE_PASSWORD_CHANGE,
        /** 必須。初回のパスワードの変更の後に済ませる（bootstrap）。 */
        AFTER_PASSWORD_CHANGE;

        public boolean required() {
            return this != NONE;
        }
    }

    /** この主体に TOTP が必須か。 */
    Requirement requirementFor(Authentication authentication);

    /** TOTP の登録・検証の入口を使ってよいか（必須の主体と、bootstrap の間に事前に登録する管理者）。 */
    boolean mayUseTotp(Authentication authentication, HttpServletRequest request);
}
