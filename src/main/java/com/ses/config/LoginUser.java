package com.ses.config;

import com.ses.common.util.SecurityHashUtil;
import com.ses.entity.SysUser;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.userdetails.UserDetails;

import org.springframework.security.core.CredentialsContainer;

import java.util.Collection;

public class LoginUser implements UserDetails, CredentialsContainer {

    private final SysUser sysUser;
    private final Collection<? extends GrantedAuthority> authorities;
    /** 認証時に束縛されたtenant。未束縛の手動principalは推測せずfail-closedする。 */
    private final String tenantId;
    /**
     * パスワードの照合に使う、読み込んだ時点の {@code sys_user.password}（hash）のSHA-256。パスワードで認証しない主体（OIDC等）はnull。
     * {@link #eraseCredentials} はhash自体を消すが、sessionの登録の時に「照合した後でパスワードが変わっていないか」を確かめるため
     * この値は残す（ENT-AUTH-A2 review P2-4(a)。hashのhashで、パスワードの推測には使えない）。
     */
    private final String passwordFingerprint;

    public LoginUser(SysUser sysUser, Collection<? extends GrantedAuthority> authorities) {
        this(sysUser, authorities, null);
    }

    public LoginUser(SysUser sysUser, Collection<? extends GrantedAuthority> authorities, String tenantId) {
        this(sysUser, authorities, tenantId, null);
    }

    private LoginUser(SysUser sysUser, Collection<? extends GrantedAuthority> authorities, String tenantId,
                      String passwordFingerprint) {
        this.sysUser = sysUser;
        this.authorities = authorities;
        this.tenantId = tenantId;
        this.passwordFingerprint = passwordFingerprint;
    }

    /** パスワードの照合で認証する主体（{@link CustomUserDetailsService}）。照合に使うhashの指紋を持つ。 */
    public static LoginUser forPasswordLogin(SysUser sysUser, Collection<? extends GrantedAuthority> authorities,
                                             String tenantId) {
        return new LoginUser(sysUser, authorities, tenantId, passwordFingerprint(sysUser.getPassword()));
    }

    /**
     * 照合に使ったパスワードが、今の行のものか。パスワードの照合で認証していない主体（OIDC等）は判定の対象外で常にtrue。
     *
     * @param currentPasswordHash 今の {@code sys_user.password}
     */
    public boolean isPasswordCurrent(String currentPasswordHash) {
        return passwordFingerprint == null || passwordFingerprint.equals(passwordFingerprint(currentPasswordHash));
    }

    private static String passwordFingerprint(String passwordHash) {
        return SecurityHashUtil.sha256(passwordHash == null ? "" : passwordHash);
    }

    @Override
    public void eraseCredentials() {
        if (sysUser != null) {
            sysUser.setPassword(null);
        }
    }

    public SysUser getSysUser() {
        return sysUser;
    }

    /** 認証済みユーザーへ固定されたtenantを返す。認証主体以外からtenantを解決しない。 */
    public String getTenantId() {
        return tenantId != null ? tenantId : (sysUser == null ? null : sysUser.getTenantId());
    }

    @Override
    public Collection<? extends GrantedAuthority> getAuthorities() {
        return authorities;
    }

    @Override
    public String getPassword() {
        return sysUser.getPassword();
    }

    @Override
    public String getUsername() {
        return sysUser.getUsername();
    }

    @Override
    public boolean isAccountNonExpired() {
        return true;
    }

    @Override
    public boolean isAccountNonLocked() {
        // locked_until が未来日時ならロック中
        return sysUser.getLockedUntil() == null
                || !sysUser.getLockedUntil().isAfter(java.time.LocalDateTime.now());
    }

    @Override
    public boolean isCredentialsNonExpired() {
        return true;
    }

    @Override
    public boolean isEnabled() {
        return sysUser.getStatus() != null && sysUser.getStatus() == 1;
    }
}
