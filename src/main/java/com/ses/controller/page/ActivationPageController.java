package com.ses.controller.page;

import com.ses.service.security.LocalAccountPolicy;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.server.ResponseStatusException;

/**
 * 設定コードでの本人の設定の画面（未認証。コードは URL の fragment で受け、server へは body だけで送る）。どの目的のコードも受け付けない
 * 構成では 404。シングルサインオンの方式では、緊急の口座の登録し直しのコードだけを受け付ける（目的の判定は API の照会で行う）。
 */
@Controller
@RequiredArgsConstructor
public class ActivationPageController {

    private final LocalAccountPolicy localAccountPolicy;

    @GetMapping("/activate")
    public String activate(HttpServletResponse response) {
        if (!localAccountPolicy.isActivationEntranceOpen()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Referrer-Policy", "no-referrer");
        return "activation/activate";
    }
}
