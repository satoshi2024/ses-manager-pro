package com.ses.controller.page;

import com.ses.config.LoginUser;
import com.ses.config.PasswordChangeEnforcementFilter;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 初回ログイン時のパスワード変更画面（配備決定-3）。
 *
 * <p>{@code PasswordChangeEnforcementFilter} が変更前の画面遷移をすべてここへredirectする
 * （pathは {@code PasswordChangeEnforcementFilter.CHANGE_PAGE} と同じ）。sidebarや通知を持つ共通layoutは
 * 使わない（変更前は遮断されて表示できないため）。変更は既存の {@code PUT /api/profile/password} で行う。
 *
 * <p>通常ログイン中の利用者が開いた場合は初回向け文言を出さず、元の画面へ戻る導線を出す（#429）。
 */
@Controller
public class PasswordChangePageController {

    @GetMapping("/password/change")
    public String change(Authentication authentication, HttpServletRequest request, Model model) {
        model.addAttribute("passwordChangeRequired", isChangeRequired(authentication, request));
        return "password/change";
    }

    /** sessionの印か、login時に読んだ主体の変更要求フラグのどちらかがあれば初回変更が済んでいない。 */
    private boolean isChangeRequired(Authentication authentication, HttpServletRequest request) {
        HttpSession session = request == null ? null : request.getSession(false);
        if (PasswordChangeEnforcementFilter.isChangeRequired(session)) {
            return true;
        }
        return authentication != null
                && authentication.getPrincipal() instanceof LoginUser principal
                && principal.getSysUser() != null
                && Integer.valueOf(1).equals(principal.getSysUser().getPasswordChangeRequired());
    }
}
