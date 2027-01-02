package com.ses.controller.page;

import com.ses.config.gl.GeneralLedgerProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/** 要員ポータル（経費申請）ページ。 */
@Controller
@RequestMapping("/my")
public class MyExpensePageController {

    @Autowired(required = false)
    private GeneralLedgerProperties generalLedgerProperties;

    @Autowired
    private StaffSelfPageSupport staffSelfPageSupport;

    @GetMapping("/expenses")
    public String expenses(Model model) {
        staffSelfPageSupport.prepare(model);
        model.addAttribute("glEnabled", generalLedgerProperties != null && generalLedgerProperties.isEnabled());
        return "my-expenses/index";
    }
}
