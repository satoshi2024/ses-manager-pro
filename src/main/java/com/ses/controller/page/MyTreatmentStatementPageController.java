package com.ses.controller.page;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 本人に交付された明示書の画面（#1091）。雇入れ時・派遣時の待遇明示書と
 * 就業条件明示書を本人が開ける入口。データは /api/my/treatment-statements。
 */
@Controller
@RequestMapping("/my/treatment-statements")
@PreAuthorize("hasRole('要員')")
public class MyTreatmentStatementPageController {

    @GetMapping
    public String index() {
        return "my/treatment-statements";
    }
}
