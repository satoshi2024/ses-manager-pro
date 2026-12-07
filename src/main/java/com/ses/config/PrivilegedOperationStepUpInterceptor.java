package com.ses.config;

import com.ses.service.security.PrivilegedSessionPolicy;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.List;
import java.util.Set;

/**
 * 管理の変更の直前の確認（step-up。ENT-AUTH-F1 裁定7）。prod の LOCAL の方式の local の session が、下の API の変更（POST・PUT・PATCH・
 * DELETE）を呼ぶ前に、15分以内の認証アプリの確認を求める（{@link PrivilegedSessionPolicy#requireStepUp}。古ければ 403
 * {@code STEP_UP_REQUIRED} で、画面は共通の modal で確かめてやり直す）。OIDC の方式・OIDC の session・prod 以外・本番初回の bootstrap の
 * session・初回のパスワードの変更（変更の画面だけに止められた session）は対象外。
 *
 * <p>対象: 設定・外部 ID の連携先・緊急の incident・利用者と権限・機能の開放・NF07・管理者による認証アプリの解除・自分のパスワードの変更、
 * 外部連携（integration hub の client・認証情報・購読・再送）・外部の口座・会計の接続と freee の接続の解除・NF02/NF03 の所有の修理・組織
 * （ENT-AUTH-F1b P3-6。freee の接続の開始 {@code GET /integrations/freee/authorize} は画面の遷移のため対象にならない）。
 * 判定の部品が無い slice（{@code @WebMvcTest} 等）では何もしない（部品は {@code ObjectProvider} で受ける）。</p>
 */
public class PrivilegedOperationStepUpInterceptor implements HandlerInterceptor {

    /** 対象の path（{@code WebConfig} が登録に使う）。 */
    public static final List<String> PATHS = List.of("/api/system-configs/**", "/api/identity-providers/**",
            "/api/security/break-glass/**", "/api/users/**", "/api/permission-groups/**", "/api/role-menus/**",
            "/api/feature-enablement/**", "/api/privacy/**", "/api/security/mfa/*/reset", "/api/profile/password",
            // ENT-AUTH-F1b P3-6: 外部連携の client・認証情報の発行、外部の口座、会計の接続と freee の接続の解除、所有の修理、組織
            "/api/integration-hub/**", "/api/external-accounts/**", "/api/accounting/connections/**", "/integrations/freee/**",
            "/api/admin/nf02-nf03/ownership-repair/**", "/api/organizations/**");

    private static final Set<String> MUTATING_METHODS = Set.of("POST", "PUT", "PATCH", "DELETE");

    private final ObjectProvider<PrivilegedSessionPolicy> policy;

    public PrivilegedOperationStepUpInterceptor(ObjectProvider<PrivilegedSessionPolicy> policy) {
        this.policy = policy;
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        if (!(handler instanceof HandlerMethod) || !MUTATING_METHODS.contains(request.getMethod())) {
            return true;
        }
        if (forcedPasswordChange(request)) {
            // 初回・再設定の後のパスワードの変更（他の操作は止められた session。現在のパスワードも確かめる）。この間は確認の API も
            // 止められているため、確認を求めると変更できない
            return true;
        }
        PrivilegedSessionPolicy current = policy.getIfAvailable();
        if (current != null) {
            // 確認が要らなければ何もしない。要るのに古い・使えない session なら例外（API の共通の例外 handler が 403 にする）
            current.requireStepUp(SecurityContextHolder.getContext().getAuthentication(), request);
        }
        return true;
    }

    private static boolean forcedPasswordChange(HttpServletRequest request) {
        if (!PasswordChangeEnforcementFilter.isChangeEndpoint(request.getMethod(),
                com.ses.common.util.RequestPaths.pathWithinApplication(request))) {
            return false;
        }
        jakarta.servlet.http.HttpSession session = request.getSession(false);
        try {
            return session != null && session.getAttribute(PasswordChangeEnforcementFilter.PASSWORD_CHANGE_REQUIRED_ATTRIBUTE) != null;
        } catch (IllegalStateException invalidated) {
            return false;
        }
    }
}
