package com.ses.service.security;

import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import com.ses.service.security.MfaRequirementPolicy.Requirement;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.List;

/**
 * 設定コードで管理する local の利用者か（ENT-AUTH-E A）。local のログインが開いていて、第二要素の判定の部品が「一般の local の利用者」と
 * 答える利用者。緊急の口座・初期管理者と、パスワードだけで入る構成（dev・試験の既定）の利用者は含まない。
 *
 * <p>含む利用者は、パスワードを管理者が決められず（設定コードだけ）、パスワードだけで認証アプリを登録できない（B5）。</p>
 */
@Component
public class LocalAccountPolicy {

    private final SecondFactorAccess secondFactorAccess;
    private final OidcSecurityProperties oidcProperties;

    public LocalAccountPolicy(SecondFactorAccess secondFactorAccess, OidcSecurityProperties oidcProperties) {
        this.secondFactorAccess = secondFactorAccess;
        this.oidcProperties = oidcProperties;
    }

    /** 設定コードの入口を開くか（local のログインを開いている構成だけ。閉じている本番では、画面も API も無いものとして扱う）。 */
    public boolean isActivationOpen() {
        return oidcProperties.isLocalLoginEnabled();
    }

    /** この利用者（まだ保存していない利用者は id なしでよい）が、設定コードで管理する local の利用者か。 */
    public boolean isManaged(SysUser user) {
        if (user == null || !StringUtils.hasText(user.getUsername()) || !oidcProperties.isLocalLoginEnabled()) {
            return false;
        }
        SysUser subject = new SysUser();
        subject.setId(user.getId() == null ? 0L : user.getId());
        subject.setUsername(user.getUsername());
        subject.setRole(user.getRole());
        subject.setTenantId(tenantId());
        List<SimpleGrantedAuthority> authorities = List.of(new SimpleGrantedAuthority("ROLE_" + user.getRole()));
        return secondFactorAccess.requirementFor(UsernamePasswordAuthenticationToken.authenticated(
                new LoginUser(subject, authorities, tenantId()), null, authorities)) == Requirement.LOCAL_USER;
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}
