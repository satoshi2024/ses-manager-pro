package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * 健康管理の画面（#1260〜#1263）。到達可否は MenuPermissionFilter の action 判定と
 * service の再確認が決める（割当ての無い管理者・HRは403）。
 */
@Controller
public class HealthPageController {

    @GetMapping("/health")
    public String workers(Model model) {
        model.addAttribute("healthTab", "workers");
        return "health/list";
    }

    @GetMapping("/health/checkups")
    public String checkups(Model model) {
        model.addAttribute("healthTab", "checkups");
        return "health/list";
    }

    @GetMapping("/health/doctor-interviews")
    public String doctorInterviews(Model model) {
        model.addAttribute("healthTab", "interviews");
        return "health/list";
    }

    @GetMapping("/health/stress-checks")
    public String stressChecks(Model model) {
        model.addAttribute("healthTab", "stress");
        return "health/list";
    }

    /** 本人の健康（要員を含む認証済み全員。自分の分だけ）。 */
    @GetMapping("/profile/health")
    public String profileHealth() {
        return "health/profile";
    }
}
