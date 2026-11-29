package com.ses.service.security;

import org.springframework.security.core.Authentication;

/**
 * 「この主体に local の TOTP（第二要素）が必須か」を決める唯一の部品（ENT-AUTH-D A2）。今は緊急の口座（break-glass）と本番初回の
 * bootstrap だけで、一般の local の利用者を必須にする時はここだけを変える（{@link Requirement#LOCAL_USER} を返す）。
 *
 * <p>判定は主体だけで行い、session の印に依らない（印の無い瞬間に「必須でない」と判定しないため。A3 review N2）。OIDC の主体には
 * 要求しない（IdP の保証で判定する）。この部品が答えるのは「どの種類の主体として必須か」だけで、パスワードの初回変更との順序・入口を
 * 使ってよいか・確かめられない時の扱いは {@link SecondFactorAccess} が決める（判定だけを替えた時に、迂回も締出しも起こさない。
 * ENT-AUTH-D2 B1・B2・B8）。</p>
 */
public interface MfaRequirementPolicy {

    enum Requirement {
        /** 必須でない。 */
        NONE,
        /** 緊急の口座。登録の有無に依らず、初回のパスワードの変更より先に済ませる。 */
        BREAK_GLASS,
        /** 本番初回の bootstrap。初回のパスワードの変更の後に済ませる（一般の利用者には使わない）。 */
        BOOTSTRAP,
        /**
         * 一般の local の利用者。登録済みなら初回のパスワードの変更より先に確かめ（パスワードだけを知る人に変更させない）、未登録なら
         * 変更の後に登録する（初期パスワードだけを知る人に登録させない）。
         */
        LOCAL_USER;

        public boolean required() {
            return this != NONE;
        }
    }

    /** この主体に TOTP が必須か。 */
    Requirement requirementFor(Authentication authentication);
}
