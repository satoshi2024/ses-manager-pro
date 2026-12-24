package com.ses.controller.page;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 雇用契約の期限画面（#1259 MR-06。人事の区分）。
 * データは /api/labor-conditions/deadlines。営業には出さない。
 */
@Controller
@RequestMapping("/labor-contract-deadlines")
@PreAuthorize("hasAnyRole('管理者','HR','マネージャー')")
public class LaborContractDeadlinePageController {

    @GetMapping
    public String index() {
        return "labor-contract-deadlines/list";
    }
}
