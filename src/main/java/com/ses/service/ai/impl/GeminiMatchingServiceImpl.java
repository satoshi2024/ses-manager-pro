package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.AiConfig;
import com.ses.dto.ai.MatchResultDto;
import com.ses.service.ai.AiExecutionGateway;
import com.ses.service.ai.AiGatewayRequest;
import com.ses.common.exception.BusinessException;
import com.ses.service.ai.AiGatewayResult;
import com.ses.service.ai.AiMatchingExplanationExecutor;
import com.ses.service.ai.AiMatchingScopeGuard;
import com.ses.service.ai.AiMatchingService;
import com.ses.service.ai.AiOrdinaryExternalSendPolicy;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * マッチングの唯一の実装（#724 AI-05）。クラス名は旧 provider 別実装の名残で、provider 非依存。
 *
 * <p>候補検索・採点・理由は常に {@link RuleMatchingEngine}（規則）で行い、スコアと並び順は
 * 規則スコアで確定する。外部 AI の説明（理由・アピールポイントの文章）は、用途許可
 * {@code ai.ordinary-external-send.matching} がある場合だけ上に重ねる。許可が無い場合・
 * local provider の場合は外部送信せず、規則の結果をそのまま返す。</p>
 *
 * <p>AI がスコアを返しても採用しない（#724 AI-04）。AI 呼出し・解析に失敗した候補は
 * 規則の理由・アピールポイントに「AI の説明なし」の印を付けて返す。</p>
 *
 * <p>AI 説明には全体締切り・説明cache・上位件数上限・利用上限429での停止を
 * {@link AiMatchingExplanationExecutor} で重ねる（#724 AI-06）。締切り・件数上限・429で
 * 説明が付かない候補も、規則エンジンの理由・アピールポイントに印を付けて返す。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class GeminiMatchingServiceImpl implements AiMatchingService {

    /** #658 AI説明を付ける上位件数の上限。候補全件へAIを呼ばないための呼び出し回数上限でもある。 */
    static final int MAX_AI_EXPLANATIONS = RuleMatchingEngine.MAX_CANDIDATES;

    /** AI 説明が付けられなかった候補の理由末尾に付ける印（#724 AI-04）。 */
    static final String NO_AI_EXPLANATION_MARK = "（AI の説明なし）";

    private final RuleMatchingEngine ruleMatchingEngine;
    private final AiMatchingScopeGuard matchingScopeGuard;
    private final AiExecutionGateway aiExecutionGateway;
    private final AiConfig aiConfig;
    private final ObjectMapper objectMapper;
    /** #724 AI-06 説明全体の締切り・件数上限・cache。 */
    private final AiMatchingExplanationExecutor explanationExecutor;

    @Override
    public List<MatchResultDto> findMatchingProjects(Long engineerId) {
        return findMatchingProjects(engineerId, matchingScopeGuard.createContext());
    }

    @Override
    public List<MatchResultDto> findMatchingProjects(Long engineerId, CopilotExecutionContext context) {
        return withOptionalAiExplanation(
                ruleMatchingEngine.findMatchingProjects(engineerId, context), context);
    }

    @Override
    public List<MatchResultDto> findMatchingEngineers(Long projectId) {
        return findMatchingEngineers(projectId, matchingScopeGuard.createContext());
    }

    @Override
    public List<MatchResultDto> findMatchingEngineers(Long projectId, CopilotExecutionContext context) {
        return withOptionalAiExplanation(
                ruleMatchingEngine.findMatchingEngineers(projectId, context), context);
    }

    /**
     * 規則結果へ AI 説明を重ねる唯一の入口。用途許可が無ければ外部送信せず規則結果をそのまま返す。
     * 並び順は規則スコアのまま変えない（AI 説明の成否・内容で並べ直さない）。
     *
     * <p>説明は設定件数（{@code ai.matching-explanation.max-explanations}、既定5件）まで、
     * 全体締切り（同 deadline-ms、既定15秒）の中で付ける（AI-06）。</p>
     */
    private List<MatchResultDto> withOptionalAiExplanation(
            List<RuleMatchingEngine.ScoredCandidate> candidates, CopilotExecutionContext context) {
        if (AiOrdinaryExternalSendPolicy.permits(aiConfig, AiGatewayRequest.USE_MATCHING)) {
            applyAiExplanations(candidates, context);
        }
        return candidates.stream().map(RuleMatchingEngine.ScoredCandidate::dto).toList();
    }

    /**
     * 上位候補へ順に AI 説明を付ける。件数上限（既定上位5件）・全体締切り・利用上限429の後は
     * AIを呼ばず、規則の理由に「AI の説明なし」の印を付ける（AI-06）。
     * 1件の失敗は fillMatchExplanation 内でその候補だけの印に閉じ、他の候補を落とさない。
     * provider呼出しの別thread化と文脈引継ぎは {@link AiMatchingExplanationExecutor} が行う。
     */
    private void applyAiExplanations(List<RuleMatchingEngine.ScoredCandidate> candidates,
                                     CopilotExecutionContext context) {
        int maxExplanations = Math.min(explanationExecutor.maxExplanations(), MAX_AI_EXPLANATIONS);
        AiMatchingExplanationExecutor.Deadline deadline = explanationExecutor.newDeadline();
        boolean aiUnavailable = false;
        for (int i = 0; i < candidates.size(); i++) {
            RuleMatchingEngine.ScoredCandidate candidate = candidates.get(i);
            MatchResultDto dto = candidate.dto();
            if (aiUnavailable || i >= maxExplanations || deadline.expired()) {
                markNoAiExplanation(dto);
            } else {
                aiUnavailable = !fillMatchExplanation(dto, candidate, context, deadline);
            }
            // #724 AI-04: 表示・記録されるスコアは常に規則スコア。AI 応答の score は採用しない。
            dto.setScore(candidate.ruleScore());
        }
    }

    /** @return 後続候補もAIを試してよいか（利用上限429の後は試さない） */
    private boolean fillMatchExplanation(MatchResultDto dto, RuleMatchingEngine.ScoredCandidate candidate,
                                         CopilotExecutionContext context,
                                         AiMatchingExplanationExecutor.Deadline deadline) {
        Map<String, Object> fields = candidate.fields();
        String cacheKey = AiMatchingExplanationExecutor.cacheKey(
                context == null ? null : context.tenantId(),
                context == null ? null : context.legalEntityId(),
                dto.getEngineerId(), dto.getProjectId(), dto.getBpAvailabilityId(), fields);
        try {
            Optional<String> explanation = explanationExecutor.explain(cacheKey, deadline, () -> {
                AiGatewayResult result = aiExecutionGateway.execute(AiGatewayRequest.legacyMatching(context)
                        .trustedInstruction("""
                                あなたはSES営業アシスタントです。提示された要員・案件情報のみを根拠に
                                （内部用語や項目名を出力に含めないでください）
                                マッチ理由とアピールポイントをJSONで返してください。HTMLは禁止です。
                                スコアは出力しないでください（スコアは規則で確定済みです）。
                                {"reason":"...","sellingPoints":"..."}
                                """)
                        .allowlistedFields(fields)
                        .persistRun(false)
                        .requireJson(true)
                        .build());
                return result.getText();
            });
            if (explanation.isEmpty()) {
                // 締切り超過・executor飽和。規則エンジンの理由に印を付けて返す。
                markNoAiExplanation(dto);
                return true;
            }
            parseAiResponseIntoDto(explanation.get(), dto, candidate.ruleScore());
            return true;
        } catch (BusinessException e) {
            log.warn("AI match explanation failed: category=PIPELINE_ERROR safety=REDACTED");
            markNoAiExplanation(dto);
            // 利用上限429は後続候補でも同じ結果になるため、拒否監査を量産せず規則の理由で返す。
            return e.getCode() != 429;
        } catch (Exception e) {
            log.warn("AI match explanation failed: category=PIPELINE_ERROR safety=REDACTED");
            markNoAiExplanation(dto);
            return true;
        }
    }

    /**
     * AI 応答から理由・アピールポイントだけを取り込む。score は読まない。
     * 理由が取れない応答は失敗として扱い、規則の理由に「AI の説明なし」の印を付ける。
     */
    private void parseAiResponseIntoDto(String aiResponse, MatchResultDto dto, int defaultScore) {
        try {
            // #724 AI-07 コードブロック・説明文の除去と用途schema検査は共通parserへ集約。
            com.fasterxml.jackson.databind.JsonNode root = com.ses.service.ai.AiResponseJsonParser.parse(
                    objectMapper, aiResponse, AiGatewayRequest.USE_MATCHING);
            String reason = root.hasNonNull("reason") && root.get("reason").isTextual()
                    ? root.get("reason").asText() : null;
            if (reason == null || reason.isBlank()) {
                markNoAiExplanation(dto);
                return;
            }
            dto.setReason(reason);
            if (root.hasNonNull("sellingPoints") && root.get("sellingPoints").isTextual()
                    && !root.get("sellingPoints").asText().isBlank()) {
                dto.setSellingPoints(root.get("sellingPoints").asText());
            }
            dto.setAiExplanationAvailable(true);
        } catch (Exception e) {
            log.warn("AI response parse failed: category=PARSE_ERROR responseBytes={} safety=REDACTED",
                    responseByteLength(aiResponse));
            markNoAiExplanation(dto);
        }
    }

    /** 規則の理由・アピールポイントを残し、「AI の説明なし」の印だけを付ける（#724 AI-04）。 */
    private void markNoAiExplanation(MatchResultDto dto) {
        dto.setAiExplanationAvailable(false);
        String reason = dto.getReason();
        if (reason != null && !reason.endsWith(NO_AI_EXPLANATION_MARK)) {
            dto.setReason(reason + NO_AI_EXPLANATION_MARK);
        }
    }

    private static int responseByteLength(String response) {
        return response == null ? 0
                : response.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
}
