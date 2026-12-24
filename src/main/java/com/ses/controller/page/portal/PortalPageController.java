package com.ses.controller.page.portal;

import com.ses.service.SystemConfigService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * portal画面（/portal/**）。内部sidebar/layoutを流用しない専用画面（design §4）。
 */
@Controller
@RequiredArgsConstructor
public class PortalPageController {

    private final SystemConfigService systemConfigService;
    private final com.ses.service.portal.PortalTermsService termsService;

    @GetMapping("/portal/login")
    public String login(@RequestParam(required = false) String returnUrl, Model model) {
        // メール通知等のリンクから戻るための相対URL（open redirect防止: design §5）。
        // 相対パス（先頭が単一の/）かつスキーム///を含まないものだけを許可する。
        model.addAttribute("returnUrl", safeReturnUrl(returnUrl));
        return "portal/login";
    }

    /** open redirect拒否: 相対パスのみ許可。不正値は既定の/portalへ。 */
    private String safeReturnUrl(String returnUrl) {
        if (returnUrl == null || returnUrl.isBlank()) {
            return "/portal";
        }
        String candidate = returnUrl.trim();
        if (!candidate.startsWith("/") || candidate.startsWith("//") || candidate.startsWith("/\\")
                || candidate.contains("://") || candidate.contains("\\")) {
            return "/portal";
        }
        return candidate;
    }

    @GetMapping("/portal/accept-invitation")
    public String acceptInvitation() {
        return "portal/accept-invitation";
    }

    @GetMapping("/portal/forgot-password")
    public String forgotPassword() {
        return "portal/forgot-password";
    }

    @GetMapping("/portal/reset-password")
    public String resetPassword() {
        return "portal/reset-password";
    }

    @GetMapping("/portal/change-password")
    public String changePassword() {
        return "portal/change-password";
    }

    @GetMapping("/portal/terms")
    public String terms(Model model) {
        model.addAttribute("termsVersion",
                systemConfigService.getString("portal.terms.current-version", "1"));
        // 管理者が編集して発行した本文があればそれを表示する（#1204）。
        // 無い旧版はnullで、画面は既定本文（多言語）を表示する。
        model.addAttribute("termsBody", termsService.currentBody());
        return "portal/terms";
    }

    @GetMapping("/portal")
    public String index() {
        org.springframework.security.core.Authentication authentication =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof com.ses.portal.PortalLoginUser user) {
            if ("CUSTOMER".equals(user.getOrgType())) {
                return "redirect:/portal/customer";
            }
            if ("BP".equals(user.getOrgType())) {
                return "redirect:/portal/bp";
            }
        }
        return "redirect:/portal/login";
    }

    @GetMapping("/portal/customer")
    public String customer() {
        return portalViewFor("CUSTOMER", "portal/customer/index");
    }

    @GetMapping("/portal/bp")
    public String bp() {
        return portalViewFor("BP", "portal/bp/index");
    }

    /**
     * 組織種別と異なるポータル画面は開かせず、自組織のポータルへ戻す（#460）。
     * API側の認可に頼ると画面だけ開いて種別が誤表示され、読み込み失敗になるため画面側でも検査する。
     */
    private String portalViewFor(String requiredOrgType, String view) {
        org.springframework.security.core.Authentication authentication =
                org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null
                && authentication.getPrincipal() instanceof com.ses.portal.PortalLoginUser user) {
            if (requiredOrgType.equals(user.getOrgType())) {
                return view;
            }
            if ("CUSTOMER".equals(user.getOrgType())) {
                return "redirect:/portal/customer";
            }
            if ("BP".equals(user.getOrgType())) {
                return "redirect:/portal/bp";
            }
        }
        return "redirect:/portal/login";
    }
}
