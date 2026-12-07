package com.ses.config;

/**
 * 企業が導入の時に選ぶログインの方式（ENT-AUTH-F1 裁定1）。prod は {@code LOGIN_MODE}（{@code app.security.login-mode}）が必須で、
 * 起動の後に切り替えることも、IdP の障害の時に自動で退避することも無い。
 *
 * <ul>
 *   <li>{@link #OIDC}: 全ての利用者が企業の IdP（多要素の保証つき）でログインする。local のパスワードは緊急の口座と初回の bootstrap だけ。</li>
 *   <li>{@link #LOCAL}: IdP の無い企業。全ての利用者が local のパスワードと認証アプリ（TOTP）でログインする。</li>
 * </ul>
 */
public enum LoginMode {
    OIDC,
    LOCAL;

    /** 方式の property。 */
    public static final String PROPERTY = "app.security.login-mode";
    /** 方式の環境変数。 */
    public static final String VARIABLE = "LOGIN_MODE";

    /** 原文が正確に {@code OIDC} か {@code LOCAL} の時だけ返す（大文字小文字・前後の空白の違いは受けない）。それ以外は null。 */
    public static LoginMode parse(String raw) {
        if ("OIDC".equals(raw)) {
            return OIDC;
        }
        if ("LOCAL".equals(raw)) {
            return LOCAL;
        }
        return null;
    }
}
