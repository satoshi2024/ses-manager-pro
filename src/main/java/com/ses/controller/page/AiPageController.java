package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * AIマッチングコントローラー
 */
@Controller
@RequestMapping("/ai")
@lombok.RequiredArgsConstructor
public class AiPageController {

    private final com.ses.config.AiConfig aiConfig;

    /**
     * AIマッチング画面
     */
    @GetMapping("/matching")
    public String matching(Model model) {
        model.addAttribute("currentUri", "/ai/matching");
        // mock/rule、または外部送信無効時はモック応答である旨を画面に明示する（#442）
        String provider = aiConfig.getProvider() == null ? "mock" : aiConfig.getProvider();
        boolean mockMode = !"gemini".equalsIgnoreCase(provider) || !aiConfig.isExternalSendEnabled();
        model.addAttribute("aiMockMode", mockMode);
        return "ai/matching";
    }
}
