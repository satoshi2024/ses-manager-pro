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
        // #442/#657 実際の動きに合わせる: マッチングが通常機能の外部送信許可
        // （ai.ordinary-external-send）で外部providerへ送れる場合だけモック表示を消す。
        // mock/rule・未登録値・許可不足（NF08のexternal-sendだけ有効な場合を含む）は表示を残す。
        boolean mockMode = !com.ses.service.ai.AiOrdinaryExternalSendPolicy.permits(
                aiConfig, com.ses.service.ai.AiGatewayRequest.USE_MATCHING);
        model.addAttribute("aiMockMode", mockMode);
        // #724 AI-09（D-2=B）: AIチャットの入口は外部AIのチャット許可時だけ出す。
        // local provider（mock/rule）では画面はマッチングだけになる。許可時は
        // 「氏名・会社名を書かない」注意を常時表示する（ai.chat.piiNotice）。
        boolean chatAvailable = com.ses.service.ai.AiOrdinaryExternalSendPolicy.permits(
                aiConfig, com.ses.service.ai.AiGatewayRequest.USE_CHAT);
        model.addAttribute("aiChatAvailable", chatAvailable);
        return "ai/matching";
    }
}
