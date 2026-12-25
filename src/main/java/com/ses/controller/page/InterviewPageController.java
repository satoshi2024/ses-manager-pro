package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/** 面談の予定画面（#1254）。 */
@Controller
@RequestMapping("/interview")
public class InterviewPageController {

    @GetMapping("/list")
    public String list() {
        return "interview/list";
    }

    @GetMapping
    public String index() {
        return "interview/list";
    }
}
