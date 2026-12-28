package com.ses.controller.page;

import com.ses.config.gl.GeneralLedgerProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/** 経費管理（管理者/マネージャー）ページ。 */
@Controller
@RequestMapping("/expenses")
public class ExpensePageController {

    @Autowired(required = false)
    private GeneralLedgerProperties generalLedgerProperties;

    @GetMapping
    public String index(Model model) {
        model.addAttribute("glEnabled", generalLedgerProperties != null && generalLedgerProperties.isEnabled());
        return "expenses/index";
    }
}
