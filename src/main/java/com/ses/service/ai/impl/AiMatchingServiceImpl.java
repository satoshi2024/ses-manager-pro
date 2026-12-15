package com.ses.service.ai.impl;

import com.ses.dto.ai.MatchResultDto;
import com.ses.service.ai.AiMatchingService;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * AIマッチングサービス実装（gemini/rule以外のprovider用）。
 *
 * <p>構造化マッチングは利用できないため、業務上の0件（空配列）に見せず
 * 503で「利用不可」を明示する（#443）。固定IDを返さないfail-closed方針は維持する。
 */
@Service
@ConditionalOnExpression("!'gemini'.equalsIgnoreCase('${ai.provider:mock}') && !'openai-compatible'.equalsIgnoreCase('${ai.provider:mock}') && !'rule'.equalsIgnoreCase('${ai.provider:mock}')")
public class AiMatchingServiceImpl implements AiMatchingService {

    @Override
    public List<MatchResultDto> findMatchingProjects(Long engineerId) {
        throw unavailable();
    }

    @Override
    public List<MatchResultDto> findMatchingProjects(Long engineerId, CopilotExecutionContext context) {
        requireContext(context);
        throw unavailable();
    }

    @Override
    public List<MatchResultDto> findMatchingEngineers(Long projectId) {
        throw unavailable();
    }

    @Override
    public List<MatchResultDto> findMatchingEngineers(Long projectId, CopilotExecutionContext context) {
        requireContext(context);
        throw unavailable();
    }

    private com.ses.common.exception.BusinessException unavailable() {
        return com.ses.common.exception.BusinessException.of(503, "error.ai.matchingUnavailable");
    }

    private void requireContext(CopilotExecutionContext context) {
        if (context == null) {
            throw com.ses.common.exception.BusinessException.of(403, "COPILOT_CONTEXT_REQUIRED");
        }
    }
}
