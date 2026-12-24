package com.ses.controller.api;

import com.ses.common.result.ApiResult;
import com.ses.dto.ai.ProposalDraftDto;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.ai.ProposalDraftService;
import com.ses.service.ai.LegacyAiEndpointBoundary;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import lombok.Data;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * AI提案文生成APIコントローラー
 */
@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiProposalController {

    private final ProposalDraftService proposalDraftService;
    private final LegacyAiEndpointBoundary endpointBoundary;

    @Data
    public static class ProposalDraftRequest {
        private Long engineerId;
        private Long projectId;
        /** 画面で入力した提案単価（#1213）。未入力は null で、単価に触れない文になる。 */
        private java.math.BigDecimal proposedUnitPrice;
    }

    /**
     * 要員IDと案件IDから提案下書き文・マッチ理由等をAIで生成する。
     */
    @PostMapping("/proposal-draft")
    public ApiResult<ProposalDraftDto> generateDraft(@RequestBody ProposalDraftRequest request) {
        AccountingTenantContextHolder.requireTenantContext();
        if (request.getEngineerId() == null || request.getProjectId() == null) {
            return ApiResult.error(400, "要員IDと案件IDは必須です");
        }
        CopilotExecutionContext context = endpointBoundary.createContext(com.ses.service.ai.AiGatewayRequest.USE_PROPOSAL_DRAFT);
        endpointBoundary.assertSameLegalEntity(request.getEngineerId(), request.getProjectId(), context);
        ProposalDraftDto draft = proposalDraftService.generateDraft(
                request.getEngineerId(), request.getProjectId(), context,
                request.getProposedUnitPrice());
        return ApiResult.success(draft);
    }
}
