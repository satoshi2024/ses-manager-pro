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
        return "contract-document/list";
    }
}
