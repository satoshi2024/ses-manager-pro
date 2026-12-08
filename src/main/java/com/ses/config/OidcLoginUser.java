package com.ses.config;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcUserInfo;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;

import java.util.Collection;
import java.util.Map;

import com.ses.entity.SysUser;

/**
 * OIDCの外部subjectを内部SysUserへ解決したprincipal。
 * getName()は外部subjectではなく既存監査・AccountLock契約の内部usernameを返す。
 *
 * <p>IdP が MFA を保証した login か（{@link #isMfaAssured()}）を login の時点の値で持つ。値を決めるのは
 * {@link OidcLoginUserService} だけで、後から変えられない（session の属性ではなく認証の主体に持たせるため、同じ browser で別の
 * 主体が login しても引き継がれない）。local の TOTP の証拠（{@link com.ses.service.security.MfaSessionEvidence}）とは
 * 別の事実で、互いに代用しない。
 */
public class OidcLoginUser extends LoginUser implements OidcUser {

    private final OidcUser delegate;
    /** IdP の MFA の保証（ID token と UserInfo を合わせた claim の amr／acr が設定の許可値に一致）を login の時に確かめたか。 */
    private final boolean mfaAssured;
    /**
     * login の照合に使った外部 ID の登録（{@code t_user_external_identity.id}）。session の登録が、利用者行の lock の下で登録がまだ承認済みかを
     * 確かめる（照合の後に解除された login の session を残さない。ENT-AUTH-F2）。試験で作る主体では null で、確かめない。
     */
    private final Long externalIdentityId;

    /** IdP の MFA の保証を確かめていない主体を作る（保証なし。試験と、保証を問わない経路のため）。 */
    public OidcLoginUser(SysUser sysUser, OidcUser delegate,
                         Collection<? extends GrantedAuthority> authorities) {
        this(sysUser, delegate, authorities, false);
    }

    /**
     * @param mfaAssured IdP が MFA を保証した login か。{@link OidcLoginUserService} が ID token と UserInfo を合わせた claim の
     *                   amr／acr を設定の許可値と照合した結果だけを渡す
     */
    public OidcLoginUser(SysUser sysUser, OidcUser delegate,
                         Collection<? extends GrantedAuthority> authorities, boolean mfaAssured) {
        this(sysUser, delegate, authorities, mfaAssured, null);
    }

    /**
     * @param externalIdentityId login の照合に使った外部 ID の登録の id（{@link OidcLoginUserService} だけが渡す）
     */
    public OidcLoginUser(SysUser sysUser, OidcUser delegate,
                         Collection<? extends GrantedAuthority> authorities, boolean mfaAssured, Long externalIdentityId) {
        super(sysUser, authorities);
        this.delegate = delegate;
        this.mfaAssured = mfaAssured;
        this.externalIdentityId = externalIdentityId;
    }

    /** login の照合に使った外部 ID の登録の id（試験で作る主体では null）。 */
    public Long getExternalIdentityId() {
        return externalIdentityId;
    }

    /**
     * IdP が MFA を保証した login か。{@code app.security.oidc.require-mfa-assurance=true}（prod は起動時検査で必須）なら、
     * 保証の無い login は {@link OidcLoginUserService} が拒否するため、成立した主体は常に true になる。false になるのは、
     * 保証を要求しない設定（prod 以外）で amr／acr が許可値に一致しなかった login だけ。
     */
    public boolean isMfaAssured() {
        return mfaAssured;
    }

    @Override
    public String getName() {
        return getUsername();
    }

    /** OIDCのtenantも内部SysUserの認証済みtenantを唯一の根拠とする。 */
    @Override
    public String getTenantId() {
        return super.getTenantId();
    }

    @Override
    public Map<String, Object> getAttributes() {
        return delegate.getAttributes();
    }

    @Override
    public Map<String, Object> getClaims() {
        return delegate.getClaims();
    }

    @Override
    public OidcUserInfo getUserInfo() {
        return delegate.getUserInfo();
    }

    @Override
    public OidcIdToken getIdToken() {
        return delegate.getIdToken();
    }
}
