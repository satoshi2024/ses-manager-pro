package com.ses.controller.page;

import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * AI評価画面コントローラー。
 * API側（AiEvaluationApiController）と同様に test/dev profile のみ有効化する。
 */
@Controller
@RequestMapping("/ai")
@Profile({"test", "dev"})
public class AiEvaluationPageController {

    /**
     * AI評価画面
     */
    @GetMapping("/evaluation")
    public String evaluation(Model model) {
        model.addAttribute("currentUri", "/ai/evaluation");
        return "ai/evaluation";
    }
}
