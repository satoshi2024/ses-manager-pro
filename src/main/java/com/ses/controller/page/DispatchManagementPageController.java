package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 「派遣管理」画面（#1020）。管理者とHRだけに付けるmenuで、
 * 最初のタブは「派遣元事業所」。後続の子issueがタブを足す前提の器にする。
 */
@Controller
@RequestMapping("/dispatch-management")
public class DispatchManagementPageController {

    @GetMapping
    public String index() {
        return "dispatch-management/list";
    }
}
