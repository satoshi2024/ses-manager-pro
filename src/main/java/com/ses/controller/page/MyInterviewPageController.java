package com.ses.controller.page;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 本人が参加者の面談予定の画面（PR #1283 review 中1）。
 * 要員あて面談通知の遷移先。データは /api/my/interviews（本人の分だけ・メモなし）。
 * 到達可否は SecurityConfig の /my/**（要員のみ）と本注釈が決める。
 */
@Controller
@RequestMapping("/my/interviews")
@PreAuthorize("hasRole('要員')")
public class MyInterviewPageController {

    @GetMapping
    public String index() {
        return "my/interviews";
    }
}
