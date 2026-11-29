package com.ses.controller.page;

import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;

/** 設定コードでの本人の設定の画面（未認証。コードは URL の fragment で受け、server へは body だけで送る）。 */
@Controller
public class ActivationPageController {

    @GetMapping("/activate")
    public String activate(HttpServletResponse response) {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        return "activation/activate";
    }
}
