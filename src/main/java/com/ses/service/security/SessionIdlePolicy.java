package com.ses.service.security;

import com.ses.common.constant.StatusConstants;
import com.ses.config.LocalPasswordLoginPolicy;
import com.ses.config.LoginModePolicy;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import jakarta.servlet.ServletContext;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 操作しないで session が切れるまでの長さの、唯一の決め方（#1527）。
 *
 * <p>ログインの方式が LOCAL の一般の利用者（営業・HR・マネージャー・要員）だけを {@code employee-idle-timeout-minutes}（既定 120 分）に
 * する。管理者・緊急の口座・初期管理者・OIDC の利用者・知らないロールは、今までの {@code idle-timeout-minutes}（既定 30 分）のまま。
 * ロールは session の認証の主体から読み、要求ごとの SQL を増やさない（ロールの変更は、その人の全ての session を失効させる）。</p>
 *
 * <p>期限は、永続 session の行（{@code PersistentSessionServiceImpl}）と servlet の session の両方にある。短い方が効くため、
 * ログインを終えるたびに {@link #applyTo} で servlet の側もそろえる。</p>
 */
@Component
public class SessionIdlePolicy {

    /** 長くしてよいロール（ここに無いロールは短いまま。管理者を足さない）。 */
    public static final Set<String> EMPLOYEE_ROLES = Set.of(StatusConstants.ROLE_SALES, StatusConstants.ROLE_HR,
            StatusConstants.ROLE_MANAGER, "要員");

    private final PersistentSessionProperties properties;
    private final OidcSecurityProperties oidcProperties;
    private final Supplier<LoginModePolicy> loginMode;

    @Autowired
    public SessionIdlePolicy(PersistentSessionProperties properties, OidcSecurityProperties oidcProperties,
                             ObjectProvider<LoginModePolicy> loginMode) {
        this(properties, oidcProperties, loginMode::getIfAvailable);
    }

    /** 方式の読み口を直接渡す生成（単体の試験等）。 */
    public SessionIdlePolicy(PersistentSessionProperties properties, OidcSecurityProperties oidcProperties,
                             Supplier<LoginModePolicy> loginMode) {
        this.properties = properties;
        this.oidcProperties = oidcProperties;
        this.loginMode = loginMode;
    }

    /** 永続 session の idle の長さ（分）。 */
    public int minutesFor(Authentication authentication) {
        return Math.max(1, isEmployee(authentication) ? properties.getEmployeeIdleTimeoutMinutes()
                : properties.getIdleTimeoutMinutes());
    }

    /**
     * ログインを終えた session の、servlet の側の長さを入れ直す。同じ session で別の人が入り直しても前の人の長さを残さないよう、
     * 対象でない人では全体の既定（{@code server.servlet.session.timeout}）へ戻す。
     */
    public void applyTo(HttpSession session, Authentication authentication) {
        if (isEmployee(authentication)) {
            session.setMaxInactiveInterval((int) Duration.ofMinutes(minutesFor(authentication)).toSeconds());
        } else {
            resetToDefault(session);
        }
    }

    /** 第二要素の前の session は延ばさない（前の人の長さも残さない）。 */
    public void resetToDefault(HttpSession session) {
        ServletContext context = session.getServletContext();
        if (context != null) {
            session.setMaxInactiveInterval((int) Duration.ofMinutes(context.getSessionTimeout()).toSeconds());
        }
    }

    private boolean isEmployee(Authentication authentication) {
        LoginUser principal = AuthenticationSubjects.loginUser(authentication);
        if (principal == null || AuthenticationSubjects.isFederated(authentication)
                || LocalPasswordLoginPolicy.isReservedAccount(oidcProperties, principal.getUsername())) {
            return false;
        }
        String role = principal.getSysUser().getRole();
        LoginModePolicy mode = role == null || !EMPLOYEE_ROLES.contains(role) ? null : loginMode.get();
        return mode != null && mode.isLocal();
    }
}
