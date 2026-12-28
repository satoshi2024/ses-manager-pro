package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 顧客画面コントローラー
 */
@Controller
@RequestMapping("/customer")
@lombok.RequiredArgsConstructor
public class CustomerPageController {

    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.LegalEntityContextService>
            legalEntityContextProvider;

    /**
     * 顧客一覧画面
     */
    @GetMapping("/list")
    public String list(org.springframework.ui.Model model) {
        model.addAttribute("legalEntityMissing", isLegalEntityMissing());
        return "customer/list";
    }

    /** 法人未割当だと顧客を登録できないため、画面を開いた時点で知らせる。他の理由の失敗は画面表示を妨げない。 */
    private boolean isLegalEntityMissing() {
        com.ses.service.security.LegalEntityContextService context = legalEntityContextProvider.getIfAvailable();
        if (context == null) {
            return false;
        }
        try {
            context.requireCurrentLegalEntityId();
            return false;
        } catch (com.ses.common.exception.BusinessException e) {
            return com.ses.service.security.LegalEntityContextService.NOT_ASSIGNED_KEY.equals(e.getMessageKey());
        }
    }

    /**
     * 顧客詳細画面
     */
    @GetMapping("/{id}")
    public String detail(@org.springframework.web.bind.annotation.PathVariable Long id) {
        return "customer/detail";
    }
}
