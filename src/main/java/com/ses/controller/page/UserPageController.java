package com.ses.controller.page;

import com.ses.config.LoginMode;
import com.ses.config.LoginModePolicy;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.ProductionBootstrapMode;
import com.ses.service.security.ActionPermissionResolver;
import com.ses.service.security.BreakGlassService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * ユーザー管理画面コントローラー（管理者専用、SecurityConfigでアクセス制御）
 */
@Controller
@RequestMapping("/user")
@org.springframework.security.access.prepost.PreAuthorize("hasRole('管理者')")
public class UserPageController {

    private final ObjectProvider<com.ses.service.security.LocalAccountPolicy> localAccountPolicy;
    private final ObjectProvider<OidcSecurityProperties> oidcSecurityProperties;
    private final ObjectProvider<LoginModePolicy> loginModePolicy;
    private final ObjectProvider<BreakGlassService> breakGlassService;

    public UserPageController(ObjectProvider<com.ses.service.security.LocalAccountPolicy> localAccountPolicy,
                              ObjectProvider<OidcSecurityProperties> oidcSecurityProperties,
                              ObjectProvider<LoginModePolicy> loginModePolicy,
                              ObjectProvider<BreakGlassService> breakGlassService) {
        this.localAccountPolicy = localAccountPolicy;
        this.oidcSecurityProperties = oidcSecurityProperties;
        this.loginModePolicy = loginModePolicy;
        this.breakGlassService = breakGlassService;
    }

    /**
     * ユーザー一覧画面
     */
    @GetMapping("/list")
    public String list(org.springframework.ui.Model model, HttpServletRequest request, Authentication authentication) {
        // 作成の modal の案内を、server が password を求める条件と揃える（ENT-AUTH-E4）
        com.ses.service.security.LocalAccountPolicy policy = localAccountPolicy.getIfAvailable();
        model.addAttribute("newUserPassword", policy == null ? "REQUIRED" : policy.newUserPassword().name());
        model.addAttribute("singleSignOnEnabled", singleSignOnEnabled());
        // 「緊急の手続」の tab の、緊急の口座の登録し直し（両方式。緊急の口座のログインの入口を閉じた構成だけ出さない。ENT-BREAKGLASS-UI B2）
        model.addAttribute("breakGlassAccountResetAvailable", policy != null && policy.isBreakGlassResetOpen());
        model.addAttribute("mfaResetAvailable", mfaResetAvailable(request, authentication));
        model.addAttribute("userDeleteAvailable", userDeleteAvailable(request, authentication));
        return "user/list";
    }

    /**
     * 「認証アプリの登録を解除」の導線を出すか。API の許可の範囲と揃える（ENT-BREAKGLASS-UI B3）: 本番初回の bootstrap の session は
     * 入口の外（{@code BootstrapSessionFilter}）のため出さない。緊急の口座の session は、束ねた incident がこの操作（影響の照会と解除の
     * action）を許す時だけ出す（配備の設定による緊急の入口は許す）。部品が無い slice では、前と同じく緊急の口座の session に出さない。
     */
    private boolean mfaResetAvailable(HttpServletRequest request, Authentication authentication) {
        HttpSession session = request == null ? null : request.getSession(false);
        if (session != null && session.getAttribute(ProductionBootstrapMode.SESSION_ATTRIBUTE) != null) {
            return false;
        }
        BreakGlassService service = breakGlassService.getIfAvailable();
        if (service == null) {
            return session == null || session.getAttribute(BreakGlassService.INCIDENT_ID_ATTRIBUTE) == null;
        }
        return service.allowsInBoundSession(request, authentication, MFA_RESET_IMPACT_ACTION)
                && service.allowsInBoundSession(request, authentication, MFA_RESET_ACTION);
    }

    /**
     * 利用者の行の「削除」の導線を出すか。緊急の口座の session は、束ねた incident が削除の action を許す時だけ出す（配備の設定による緊急の
     * 入口は削除を許さないため出さない。API が拒む操作の導線を出さない。ENT-BREAKGLASS-UI B3）。それ以外の session は今までどおり出す。
     */
    private boolean userDeleteAvailable(HttpServletRequest request, Authentication authentication) {
        BreakGlassService service = breakGlassService.getIfAvailable();
        if (service == null) {
            return true;
        }
        return service.allowsInBoundSession(request, authentication, USER_DELETE_ACTION);
    }

    /** 解除の画面が呼ぶ API の action（{@code user.js}: 影響の照会と解除）と、利用者の削除の action。 */
    private static final String MFA_RESET_IMPACT_ACTION = ActionPermissionResolver.resolve("GET", "/api/security/mfa/0/reset-impact");
    private static final String MFA_RESET_ACTION = ActionPermissionResolver.resolve("POST", "/api/security/mfa/0/reset");
    private static final String USER_DELETE_ACTION = ActionPermissionResolver.resolve("DELETE", "/api/users/0");

    /**
     * 「シングルサインオン」の tab を出すか（ENT-AUTH-F2）。ログインの画面が企業の SSO の入口を出す条件（OIDC が有効で、ログインの方式が
     * LOCAL でない）と同じにする。LOCAL の方式では出さない（API の動きは変えない）。
     */
    private boolean singleSignOnEnabled() {
        OidcSecurityProperties properties = oidcSecurityProperties.getIfAvailable();
        if (properties == null || !properties.isEnabled()) {
            return false;
        }
        LoginModePolicy policy = loginModePolicy.getIfAvailable();
        return policy == null || policy.mode() != LoginMode.LOCAL;
    }
}
