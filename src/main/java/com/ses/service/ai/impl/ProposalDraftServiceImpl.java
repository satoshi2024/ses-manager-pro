package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.dto.ai.ProposalDraftDto;
import com.ses.dto.engineer.EngineerSkillDetailDto;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.entity.Customer;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.service.ai.AiAllowlistFields;
import com.ses.service.ai.AiExecutionGateway;
import com.ses.service.ai.AiGatewayRequest;
import com.ses.service.ai.AiGatewayResult;
import com.ses.service.ai.ProposalDraftService;
import com.ses.service.ai.LegacyAiEndpointBoundary;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.List;

import com.ses.dto.ai.MatchScore;

@Slf4j
@Service
@RequiredArgsConstructor
public class ProposalDraftServiceImpl implements ProposalDraftService {

    private final EngineerMapper engineerMapper;
    private final EngineerSkillMapper engineerSkillMapper;
    private final ProjectMapper projectMapper;
    private final AiExecutionGateway aiExecutionGateway;
    private final ObjectMapper objectMapper;
    private final com.ses.config.AiConfig aiConfig;
    private final com.ses.service.ai.ProposalRuleScoreCalculator ruleScoreCalculator;
    private final CustomerMapper customerMapper;

    /** controller外からの直接呼出しも同じ法人・組織・営業scopeを必ず通す。 */
    @org.springframework.beans.factory.annotation.Autowired(required = false)
    private LegacyAiEndpointBoundary endpointBoundary;

    @Override
    public ProposalDraftDto generateDraft(Long engineerId, Long projectId) {
        if (endpointBoundary == null) {
            throw BusinessException.of(503, "AI_SCOPE_BOUNDARY_UNAVAILABLE");
        }
        return generateDraft(engineerId, projectId, endpointBoundary.createContext(AiGatewayRequest.USE_PROPOSAL_DRAFT));
    }

    @Override
    public ProposalDraftDto generateDraft(Long engineerId, Long projectId,
                                          CopilotExecutionContext context) {
        return generateDraft(engineerId, projectId, context, null);
    }

    @Override
    public ProposalDraftDto generateDraft(Long engineerId, Long projectId,
                                          CopilotExecutionContext context,
                                          BigDecimal proposedUnitPrice) {
        if (endpointBoundary == null || context == null) {
            throw BusinessException.of(403, "EXECUTION_CONTEXT_REQUIRED");
        }
        endpointBoundary.assertSameLegalEntity(engineerId, projectId, context);

        // #724 AI-02: 提案の下書きは外部AI許可時だけ。local provider（mock/rule）や
        // 用途許可が無い場合は架空の下書きを出さず 503 にする（画面のボタン表示と同じ判定）。
        if (!com.ses.service.ai.AiOrdinaryExternalSendPolicy.permits(
                aiConfig, AiGatewayRequest.USE_PROPOSAL_DRAFT)) {
            throw BusinessException.of(503, "error.ai.mockUnavailable");
        }

        Engineer engineer = engineerMapper.selectById(engineerId);
        if (engineer == null) {
            throw BusinessException.of(404, "error.engineer.notFound");
        }

        Project project = projectMapper.selectById(projectId);
        if (project == null) {
            throw BusinessException.of(404, "error.project.notFound");
        }

        List<EngineerSkillDetailDto> engSkills = engineerSkillMapper.selectDetailByEngineerId(engineerId);

        MatchScore score = ruleScoreCalculator.calculate(engineer, project);

        try {
            AiGatewayResult result = aiExecutionGateway.execute(AiGatewayRequest.legacyProposalDraft(context)
                    .taskMarker("[TASK:PROPOSAL_DRAFT]")
                    .trustedInstruction(proposalInstruction(engineer, proposedUnitPrice))
                    // #1213 客先向け文のため、規則判定（priceVerdict等）・希望単価・
                    // 案件単価レンジ・要員の社内状態は渡さない。単価は画面入力の
                    // 提案単価だけ（未入力なら何も渡さず、指示文で単価に触れさせない）。
                    // 規則スコアは応答の matchScore 設定にだけ使い、AIへは送らない。
                    .allowlistedFields(AiAllowlistFields.merge(
                            AiAllowlistFields.engineerForClientProposal(engineer, engSkills),
                            AiAllowlistFields.projectForClientProposal(project, customerNamesOf(project)),
                            AiAllowlistFields.proposalPrice(proposedUnitPrice)))
                    .persistRun(true)
                    .requireJson(true)
                    .build());
            ProposalDraftDto dto = parseAiResponse(result.getText());
            // #724 AI-02: スコアはAI応答の値ではなく規則スコア。AIからは受け取らない。
            dto.setMatchScore(BigDecimal.valueOf(score.getTotalScore()));
            dto.setTraceId(result.getTraceId());
            dto.setRunId(result.getRunId());
            return dto;
        } catch (BusinessException e) {
            throw e;
        } catch (Exception e) {
            log.error("AI proposal draft failed: category=PIPELINE_ERROR safety=REDACTED");
            throw BusinessException.of(500, "error.ai.unexpected");
        }
    }

    /** 案件の顧客名（会社名・フリガナ）。案件名中の顧客名を伏せるために使う（#879）。 */
    private String[] customerNamesOf(Project project) {
        if (project == null || project.getCustomerId() == null) {
            return new String[0];
        }
        Customer customer = customerMapper.selectById(project.getCustomerId());
        return customer == null ? new String[0]
                : new String[]{customer.getCompanyName(), customer.getCompanyNameKana()};
    }

    /**
     * #659 イニシャル未登録の要員では項目名そのもの（initialName）が本文へ出ていた。
     * 値が無いときは氏名欄自体を省くよう指示し、項目名も指示文に出さない。実名はどちらでも使わない。
     */
    static String proposalInstruction(Engineer engineer) {
        return proposalInstruction(engineer, null);
    }

    static String proposalInstruction(Engineer engineer, BigDecimal proposedUnitPrice) {
        String initial = engineer == null ? null : engineer.getInitialName();
        String nameRule = initial == null || initial.isBlank()
                ? "要員のイニシャルは未登録です。氏名・イニシャル欄は本文から省き、"
                        + "「弊社エンジニア」のように書いてください。項目名やプレースホルダを出力しないでください。"
                : "要員名は提示されたイニシャルの値だけを使ってください。";
        // #1213 単価は画面入力の提案単価だけ。希望単価・上限・差額・判定・社内状態は
        // 提示していないので、推測で書かせない。未入力なら単価そのものに触れさせない。
        String priceRule = proposedUnitPrice != null && proposedUnitPrice.signum() > 0
                ? "単価は提示された提案単価の金額だけを書いてください。"
                        + "希望単価・案件単価の上限や下限・範囲内かどうかの判定・差額には触れないでください。"
                : "単価・金額には一切触れないでください。";
        return """
                あなたは優秀なSES営業担当です。提示された要員・案件情報のみを根拠に、
                提案メール本文・マッチ理由・セールスポイントをJSONで作成してください。
                スコアは出力しないでください（サーバーで規則計算します）。
                要員の情報に無い経験・実績は書かないでください。
                案件の内容（業務・業界・案件名）を、要員が経験したこととして書かないでください。
                要員の情報に案件の業務の経験が無いときは、経験が無いことを補わず、登録されたスキルと経験年数だけを書いてください。
                """ + priceRule + """
                要員の社内状態（Bench・提案中など）や社内の判定・評価を書かないでください。
                実名や連絡先は出力しないでください。内部用語や項目名を出力に含めないでください。
                """ + nameRule + """
                HTMLは出力しないでください。
                {"emailText":"...","matchReason":"...","sellingPoints":"..."}
                """;
    }

    /** モデルが指示に反して項目名を出した場合の最後の防御（#659）。括弧ごと取り除く。 */
    static String stripFieldNames(String text) {
        if (text == null) {
            return null;
        }
        return text.replaceAll("[（(]\\s*(?:engineer\\.)?initialName\\s*[）)]", "")
                .replace("engineer.initialName", "")
                .replace("initialName", "")
                // #1213 客先文へ項目名そのものが出ないよう、社内項目名も最後に落とす。
                .replace("ruleScore.priceVerdict", "")
                .replace("engineer.expectedUnitPrice", "")
                .replace("engineer.status", "")
                .replace("proposal.proposedUnitPrice", "")
                .replace("ALLOWLIST_CONTEXT", "")
                .replace("UNTRUSTED_DATA", "");
    }

    private ProposalDraftDto parseAiResponse(String aiResponse) {
        try {
            // #724 AI-07 コードブロック・説明文の除去と用途schema検査は共通parserへ集約。
            JsonNode root = com.ses.service.ai.AiResponseJsonParser.parse(
                    objectMapper, aiResponse, AiGatewayRequest.USE_PROPOSAL_DRAFT);
            ProposalDraftDto dto = new ProposalDraftDto();
            
            if (root.has("emailText")) {
                dto.setEmailText(stripFieldNames(root.get("emailText").asText()));
            }
            if (root.has("matchReason")) {
                dto.setMatchReason(stripFieldNames(root.get("matchReason").asText()));
            }
            if (root.has("sellingPoints")) {
                dto.setSellingPoints(stripFieldNames(root.get("sellingPoints").asText()));
            }
            // matchScore はAI応答からは受け取らない（#724 AI-02。呼び出し側が規則スコアを設定する）。
            return dto;
        } catch (Exception e) {
            log.warn("AI response parse failed: category=PARSE_ERROR responseBytes={} safety=REDACTED",
                    responseByteLength(aiResponse));
            throw BusinessException.of(500, "error.ai.parseError");
        }
    }

    private static int responseByteLength(String response) {
        return response == null ? 0
                : response.getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
    }
}
