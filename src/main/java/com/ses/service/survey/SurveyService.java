package com.ses.service.survey;

import com.baomidou.mybatisplus.extension.plugins.pagination.Page;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * サーベイサービス（T092 / engineer-self-service-portal-v2 B2）。
 * 集計: 未回答は平均値の母数へ含めない（design §6.1）。最低回答数config未満のsegmentは非表示（design §5）。
 * confidential（質問・コメント）はHR/管理者のみ可視。回答はconsent必須・template versionを固定する。
 */
public interface SurveyService {

    // ---- template（HR/管理者） ----
    Page<TemplateDto> pageTemplates(long current, long size);

    TemplateDto createTemplate(String templateKey, String title, String description,
                               List<QuestionDef> questions);

    TemplateDto updateTemplate(Long id, String title, String description, List<QuestionDef> questions);

    // ---- campaign（HR/管理者） ----
    Page<CampaignDto> pageCampaigns(long current, long size);

    CampaignDto createCampaign(Long templateId, String title, LocalDate periodFrom, LocalDate periodTo);

    /** DRAFT→ACTIVE。配信対象（アカウント連携済み要員）へSURVEY_CAMPAIGN通知を発行する。 */
    CampaignDto activateCampaign(Long id);

    CampaignDto closeCampaign(Long id);

    // ---- 本人（要員） ----
    List<CampaignDto> myActiveCampaigns(Long engineerId);

    MyCampaignDetail myCampaignDetail(Long engineerId, Long campaignId);

    /** 回答を一括upsertする。consent必須。template_versionは回答時点のversionに固定する。 */
    void submitAnswers(Long engineerId, Long campaignId, boolean consent, List<AnswerInput> answers);

    // ---- 集計（HR/管理者/マネージャー） ----
    AggregateResult aggregate(Long campaignId);

    /** 個別回答一覧（HR/管理者のみ。confidential commentもHR/管理者のみ）。 */
    List<ResponseView> responses(Long campaignId);

    record QuestionDef(String key, String text, String type, boolean confidential) {
    }

    record TemplateDto(Long id, String templateKey, String title, String description, String status,
                       List<QuestionDef> questions, Integer version) {
    }

    /** answered は本人一覧（myActiveCampaigns）でのみ意味を持つ（#498。管理用一覧では false）。 */
    record CampaignDto(Long id, Long templateId, String title, LocalDate periodFrom, LocalDate periodTo,
                       String status, Integer templateVersion, boolean answered) {
    }

    /** comments は質問キー→既存コメント本文（#496。再表示時の復元用。未入力の質問は含めない）。 */
    record MyCampaignDetail(Long campaignId, String title, LocalDate periodFrom, LocalDate periodTo,
                            List<QuestionDef> questions, Map<String, Integer> answers,
                            Map<String, String> comments,
                            Integer templateVersion, boolean consentFlag) {
    }

    /** comment が null は「未送信」（既存コメントを保持）、空文字は「明示クリア」（#496）。 */
    record AnswerInput(String questionKey, Integer answerValue, String comment, String commentVisibility) {
    }

    record AggregateResult(Long campaignId, String title, List<QuestionAggregate> questions,
                           List<OrganizationSegment> segments, int minAnswers,
                           RetentionRiskSummary retentionRisk) {
    }

    record RetentionRiskSummary(long totalEvaluatedEngineers, long atRiskCount, java.math.BigDecimal averageScore,
                                List<RiskFactor> topRiskFactors, boolean hidden) {
    }

    record RiskFactor(String questionKey, String questionText, java.math.BigDecimal averageScore, String reason) {
    }

    /**
     * 設問別集計。type は設問形式（SCALE1_5 / COMMENT / SCALE1_5_COMMENT）、hiddenReason は非表示の理由
     * （{@link #HIDDEN_CONFIDENTIAL} / {@link #HIDDEN_INSUFFICIENT_ANSWERS}、表示時は null）。画面が理由を出し分ける（#525）。
     */
    record QuestionAggregate(String questionKey, String text, boolean confidential, boolean hidden,
                             long answeredCount, java.math.BigDecimal average, long commentCount,
                             String type, String hiddenReason) {
    }

    /** 機密設問（HR限定）を閲覧権限のない利用者へ出さないための非表示。 */
    String HIDDEN_CONFIDENTIAL = "CONFIDENTIAL";
    /** 匿名閾値（最低回答数）に満たないための非表示。 */
    String HIDDEN_INSUFFICIENT_ANSWERS = "INSUFFICIENT_ANSWERS";

    record OrganizationSegment(Long organizationId, String organizationName, boolean hidden, long answeredEngineers,
                               List<QuestionAggregate> questions) {
    }

    record ResponseView(Long responseId, Long engineerId, String engineerName, String questionKey,
                        Integer answerValue, String comment, String commentVisibility, boolean consentFlag) {
    }
}
