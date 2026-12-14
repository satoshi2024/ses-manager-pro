package com.ses.controller.page;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
@RequestMapping("/inbound-invoice")
public class DigitalInvoiceReviewPageController {

    private final org.springframework.beans.factory.ObjectProvider<com.ses.service.invoice.provider.DigitalInvoiceProvider> providerProvider;

    public DigitalInvoiceReviewPageController(
            org.springframework.beans.factory.ObjectProvider<com.ses.service.invoice.provider.DigitalInvoiceProvider> providerProvider) {
        this.providerProvider = providerProvider;
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('管理者', 'マネージャー')")
    public String index(Model model) {
        com.ses.service.invoice.provider.DigitalInvoiceProvider provider = providerProvider.getIfAvailable();
        model.addAttribute("providerConfigured", provider != null && provider.isConfigured());
        return "invoice/inbound";
    }
}
