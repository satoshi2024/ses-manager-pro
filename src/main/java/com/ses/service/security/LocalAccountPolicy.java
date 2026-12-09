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

    /**
     * 一般の目的（初期設定・パスワードの再設定・認証アプリの再設定）の設定コードを受け付けるか（local のログインを開いている構成だけ）。
     * 閉じている構成（シングルサインオンの方式）では、一般の利用者に local のパスワードを持たせる道を作らない。
     */
    public boolean isActivationOpen() {
        return oidcProperties.isLocalLoginEnabled();
    }

    /**
     * 緊急の口座の登録し直し（{@link UserActivationPurpose#BREAK_GLASS_RESET}。二人の確認の後だけ発行する）を受け付けるか。local の
     * ログインを開いている構成に加えて、シングルサインオンの方式でも、緊急の口座のログインの入口（{@code BREAK_GLASS_LOGIN_ENABLED}。
     * 本番は両方式で必須）がある間は受け付ける（ENT-BREAKGLASS-UI の OIDC の登録し直し。利用者の決定 2026-12-08）。設定した後の
     * 緊急の口座のログインは、今までどおり緊急の入口・承認された緊急の手続がある時だけ（{@code LocalPasswordLoginPolicy#isLoginPermitted}）。
     */
    public boolean isBreakGlassResetOpen() {
        return isActivationOpen() || oidcProperties.isBreakGlassLoginEnabled();
    }

    /**
     * 設定コードの入口（{@code /activate}・{@code /api/auth/activation/**}）を開くか。どちらの目的も受け付けない構成では、画面も API も
     * 無いものとして 404 にし、DB に何も書かない。
     */
    public boolean isActivationEntranceOpen() {
        return isActivationOpen() || isBreakGlassResetOpen();
    }

    /**
     * この構成で、その目的のコードを使えるか。受け付けない目的のコードは、存在しない・終わったコードと同じに扱う（応答と照会の回数を
     * 変えず、コードの有無や目的を外から分からないようにする）。シングルサインオンの方式で使えるのは緊急の口座の登録し直しのコードだけ。
     * 照会の回数は、MFA の鍵の版が複数ある間も鍵の版の数で一定（{@code UserActivationServiceImpl#find} は見つかった版で止めない）。
     * 残る差は、受け付ける目的（緊急の口座の登録し直し）の実在するコードで、対象が今は使えない利用者の時に利用者の行を読む分だけで、
     * それを見るにはそのコードを持っている必要がある（目的の違いは、終わったコードと区別できない）。
     */
    public boolean acceptsActivationPurpose(UserActivationPurpose purpose) {
        if (purpose == null) {
            return false;
        }
        return purpose == UserActivationPurpose.BREAK_GLASS_RESET ? isBreakGlassResetOpen() : isActivationOpen();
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
     * 登録し直しを受け付ける構成（{@link #isBreakGlassResetOpen}。両方式）で、行の利用者名が設定の緊急の口座（{@code BREAK_GLASS_USERNAMES}。
     * 行の表記で照合）の、有効な管理者。緊急の口座は {@link #isManaged} に含めない（一般の設定コードは出さない）ため、この目的だけをここで
     * 許す。シングルサインオンの方式の一般の利用者は、どの目的でも対象にならない。
     */
    public boolean isBreakGlassResettable(SysUser user) {
        return user != null && isBreakGlassResetOpen() && StringUtils.hasText(user.getUsername())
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
