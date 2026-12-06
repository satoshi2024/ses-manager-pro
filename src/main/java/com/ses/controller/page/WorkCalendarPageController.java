package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/** 休日の設定（勤務の暦）の画面。データは {@code /api/work-calendars} から読む。 */
@Controller
@RequestMapping("/work-calendar")
public class WorkCalendarPageController {

    @GetMapping({"", "/list"})
    public String list() {
        return "work-calendar/list";
    }
}
