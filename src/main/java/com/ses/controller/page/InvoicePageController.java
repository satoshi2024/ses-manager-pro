package com.ses.controller.page;

import com.ses.config.gl.GeneralLedgerProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
@RequestMapping("/invoice")
public class InvoicePageController {

    @Autowired(required = false)
    private GeneralLedgerProperties generalLedgerProperties;

    @GetMapping
    public String list(Model model) {
        model.addAttribute("glEnabled", generalLedgerProperties != null && generalLedgerProperties.isEnabled());
        return "invoice/list";
    }

    @GetMapping("/{id}/print")
    public String print(@PathVariable Long id, Model model) {
        model.addAttribute("invoiceId", id);
        return "invoice/print";
    }
}
