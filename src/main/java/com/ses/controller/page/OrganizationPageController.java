package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/** 組織管理画面。業務データはAPIの組織scopeで取得する。 */
@Controller
@RequestMapping("/organization")
public class OrganizationPageController {

    /** テストスライスでは未配置でもよい（その時は案内を出さない）。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private com.ses.service.security.OrganizationScopeService organizationScopeService;

    @GetMapping({"", "/list"})
    public String list(org.springframework.ui.Model model) {
        // 最上位の組織を登録できない人には、送信前にフォームで知らせる（#1777。条件は登録APIと同じ）。
        model.addAttribute("rootOrganizationCreatable",
                organizationScopeService == null || organizationScopeService.hasFullAccess());
        return "organization/list";
    }
}
