package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * システム設定画面コントローラー（管理者専用、SecurityConfigでアクセス制御）。
 */
@Controller
@RequestMapping("/system-config")
@org.springframework.security.access.prepost.PreAuthorize("hasRole('管理者')")
public class SystemConfigPageController {

    @GetMapping
    public String index() {
        return "system-config/list";
    }

    /** 発行法人プロフィール画面（#823。システム設定配下、管理者のみ）。 */
    @GetMapping("/issuer-profile")
    public String issuerProfile() {
        return "system-config/issuer-profile";
    }
}
