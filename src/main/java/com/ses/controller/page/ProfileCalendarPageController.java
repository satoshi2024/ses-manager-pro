package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** 自分のカレンダー接続画面（#1256）。 */
@Controller
public class ProfileCalendarPageController {

    @GetMapping("/profile/calendar")
    public String calendar() {
        return "profile-calendar/index";
    }
}
