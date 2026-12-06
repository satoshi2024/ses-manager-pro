package com.ses.controller.page;

import com.ses.service.security.LocalAccountPolicy;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

/**
 * 設定コードでの本人の設定の画面（未認証。コードは URL の fragment で受け、server へは body だけで送る）。local のログインを閉じている構成
 * では 404。
 */
@Controller
@RequiredArgsConstructor
public class ActivationPageController {

    private final LocalAccountPolicy localAccountPolicy;

    @GetMapping("/activate")
    public String activate(HttpServletResponse response) {
        if (!localAccountPolicy.isActivationOpen()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        return "activation/activate";
    }
}
