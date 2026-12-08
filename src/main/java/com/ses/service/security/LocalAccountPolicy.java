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
        // 緊急の口座と初期管理者は設定コードで管理しない。それ以外は、判定の部品が「必須」と答えれば管理する（確かめられず緊急の口座
        // として答えた時も、管理する側＝管理者がパスワードを決められない側に倒す。ENT-AUTH-E review の LOGIN_MODE の一覧 6）
        if (com.ses.config.LocalPasswordLoginPolicy.isReservedAccount(oidcProperties, user.getUsername())) {
            return false;
        }
        return secondFactorAccess.requirementFor(UsernamePasswordAuthenticationToken.authenticated(
                new LoginUser(subject, authorities, tenantId()), null, authorities)).required();
    }

    /**
     * 緊急の口座の登録し直しの設定コード（{@link UserActivationPurpose#BREAK_GLASS_RESET}。二人の確認の後だけ発行する）で設定できる口座か。
     * 設定コードの入口が開いていて（local のログイン）、行の利用者名が設定の緊急の口座（{@code BREAK_GLASS_USERNAMES}。行の表記で照合）の、
     * 有効な管理者。緊急の口座は {@link #isManaged} に含めない（一般の設定コードは出さない）ため、この目的だけをここで許す。
     */
    public boolean isBreakGlassResettable(SysUser user) {
        return user != null && isActivationOpen() && StringUtils.hasText(user.getUsername())
                && com.ses.common.constant.StatusConstants.ROLE_ADMIN.equals(user.getRole())
                && Integer.valueOf(1).equals(user.getStatus())
                && oidcProperties.isBreakGlassStoredUsername(user.getUsername());
    }

    /** 利用者を作成する時の password の扱い（{@code SysUserServiceImpl#createUser} の条件と同じ。画面の案内に使う）。 */
    public enum NewUserPassword {
        /** 入力が要る（パスワードで入る構成）。 */
        REQUIRED,
        /** 入力できない（設定コードで本人が決める）。緊急の口座だけは入力が要る。 */
        ACTIVATION,
        /** 入力しなくてよい（SSO で入る）。緊急の口座だけは入力が要る。 */
        OPTIONAL
    }

    /** 通常の利用者（緊急の口座・初期管理者でない利用者）を作成する時の password の扱い。 */
    public NewUserPassword newUserPassword() {
        if (!oidcProperties.isLocalLoginEnabled()) {
            return NewUserPassword.OPTIONAL;
        }
        SysUser ordinary = new SysUser();
        ordinary.setUsername("new-user");
        ordinary.setRole("営業");
        return isManaged(ordinary) ? NewUserPassword.ACTIVATION : NewUserPassword.REQUIRED;
    }

    private String tenantId() {
        return StringUtils.hasText(oidcProperties.getTenantId()) ? oidcProperties.getTenantId() : "default";
    }
}
