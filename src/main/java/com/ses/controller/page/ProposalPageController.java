package com.ses.controller.page;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;

/**
 * 提案画面コントローラー
 */
@Controller
@RequestMapping("/proposal")
@lombok.RequiredArgsConstructor
public class ProposalPageController {

    private final com.ses.config.AiConfig aiConfig;

    /**
     * かんばん画面表示
     *
     * @return 画面パス
     */
    @GetMapping("/kanban")
    public String kanban(Model model) {
        // #724 AI-02: 「AIで下書き生成」は外部AIの提案下書き許可時だけ出す
        // （local provider では API も 503。判定は AiOrdinaryExternalSendPolicy に一本化）。
        boolean draftAvailable = com.ses.service.ai.AiOrdinaryExternalSendPolicy.permits(
                aiConfig, com.ses.service.ai.AiGatewayRequest.USE_PROPOSAL_DRAFT);
        model.addAttribute("aiProposalDraftAvailable", draftAvailable);
        return "proposal/kanban";
    }
}
