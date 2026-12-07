package com.ses.controller.page;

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

    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.LocalAccountPolicy> localAccountPolicy;

    public UserPageController(
            org.springframework.beans.factory.ObjectProvider<com.ses.service.security.LocalAccountPolicy> localAccountPolicy) {
        this.localAccountPolicy = localAccountPolicy;
    }

    /**
     * ユーザー一覧画面
     */
    @GetMapping("/list")
    public String list(org.springframework.ui.Model model) {
        // 作成の modal の案内を、server が password を求める条件と揃える（ENT-AUTH-E4）
        com.ses.service.security.LocalAccountPolicy policy = localAccountPolicy.getIfAvailable();
        model.addAttribute("newUserPassword", policy == null ? "REQUIRED" : policy.newUserPassword().name());
        return "user/list";
    }
}
