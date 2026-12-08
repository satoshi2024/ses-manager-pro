package com.ses.controller.page;

import com.ses.config.LoginMode;
import com.ses.config.LoginModePolicy;
import com.ses.config.OidcSecurityProperties;
import org.springframework.beans.factory.ObjectProvider;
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

    public UserPageController(ObjectProvider<com.ses.service.security.LocalAccountPolicy> localAccountPolicy,
                              ObjectProvider<OidcSecurityProperties> oidcSecurityProperties,
                              ObjectProvider<LoginModePolicy> loginModePolicy) {
        this.localAccountPolicy = localAccountPolicy;
        this.oidcSecurityProperties = oidcSecurityProperties;
        this.loginModePolicy = loginModePolicy;
    }

    /**
     * ユーザー一覧画面
     */
    @GetMapping("/list")
    public String list(org.springframework.ui.Model model) {
        // 作成の modal の案内を、server が password を求める条件と揃える（ENT-AUTH-E4）
        com.ses.service.security.LocalAccountPolicy policy = localAccountPolicy.getIfAvailable();
        model.addAttribute("newUserPassword", policy == null ? "REQUIRED" : policy.newUserPassword().name());
        model.addAttribute("singleSignOnEnabled", singleSignOnEnabled());
        return "user/list";
    }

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
