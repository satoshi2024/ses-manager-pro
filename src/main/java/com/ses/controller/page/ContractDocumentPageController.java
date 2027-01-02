package com.ses.controller.page;

import com.ses.config.CloudSignProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

@Controller
@RequestMapping("/contract-document")
@RequiredArgsConstructor
public class ContractDocumentPageController {

    private final CloudSignProperties cloudSignProperties;

    @GetMapping
    public String list(Model model) {
        // 連携未設定の間は画面で案内し、送信・同期操作を抑止する（#416）。
        model.addAttribute("cloudSignEnabled", cloudSignProperties.isEnabled());
        // 有効でもsandboxなら相手に法的に有効な書類は届かないため、接続先も画面に出す（#1849）。
        model.addAttribute("cloudSignProduction",
                "PRODUCTION".equalsIgnoreCase(String.valueOf(cloudSignProperties.getEnvironment()).trim()));
        return "contract-document/list";
    }
}
