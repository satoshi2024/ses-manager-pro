package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
@RequestMapping("/quotation")
@lombok.RequiredArgsConstructor
public class QuotationPageController {

    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.security.LegalEntityContextService>
            legalEntityContextProvider;
    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.IssuerProfileService>
            issuerProfileServiceProvider;

    /** 発行法人プロフィールが無いと見積書の発行者欄が不完全になるため、画面で先に知らせる。 */
    private boolean isIssuerProfileMissing() {
        com.ses.service.security.LegalEntityContextService context = legalEntityContextProvider.getIfAvailable();
        com.ses.service.IssuerProfileService issuer = issuerProfileServiceProvider.getIfAvailable();
        if (context == null || issuer == null) {
            return false;
        }
        try {
            return !issuer.hasEffectiveProfile(context.requireCurrentLegalEntityId());
        } catch (com.ses.common.exception.BusinessException e) {
            return com.ses.service.security.LegalEntityContextService.NOT_ASSIGNED_KEY.equals(e.getMessageKey());
        }
    }

    @GetMapping
    public String list(org.springframework.ui.Model model) {
        model.addAttribute("issuerProfileMissing", isIssuerProfileMissing());
        return "quotation/list";
    }
}
