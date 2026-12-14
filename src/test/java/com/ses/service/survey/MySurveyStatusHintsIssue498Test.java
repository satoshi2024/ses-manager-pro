package com.ses.service.survey;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.SurveyCampaign;
import com.ses.entity.SurveyResponse;
import com.ses.mapper.SurveyCampaignMapper;
import com.ses.mapper.SurveyResponseMapper;
import com.ses.service.survey.impl.SurveyServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * #498: 一覧の回答済/未回答表示と、必須設問未回答時に設問が分かるエラーを返すことの回帰テスト。
 */
@ExtendWith(MockitoExtension.class)
class MySurveyStatusHintsIssue498Test {

    @Mock private SurveyCampaignMapper campaignMapper;
    @Mock private SurveyResponseMapper responseMapper;

    @InjectMocks
    private SurveyServiceImpl service;

    private SurveyCampaign campaign(long id) {
        SurveyCampaign campaign = new SurveyCampaign();
        campaign.setId(id);
        campaign.setTitle("サーベイ" + id);
        campaign.setStatus("ACTIVE");
        campaign.setTemplateSnapshotVersion(1);
        campaign.setTemplateSnapshotJson("[{\"key\":\"q1\",\"text\":\"満足度\",\"type\":\"SCALE1_5\",\"confidential\":false},"
                + "{\"key\":\"q2\",\"text\":\"困りごと\",\"type\":\"COMMENT\",\"confidential\":true}]");
        return campaign;
    }

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "objectMapper", new ObjectMapper());
        ReflectionTestUtils.setField(service, "clock", Clock.system(ZoneId.of("Asia/Tokyo")));
    }

    @Test
    void 本人一覧は回答済と未回答を区別する() {
        when(campaignMapper.selectList(any())).thenReturn(List.of(campaign(10L), campaign(11L)));
        SurveyResponse answered = new SurveyResponse();
        answered.setCampaignId(10L);
        answered.setEngineerId(7L);
        when(responseMapper.selectList(any())).thenReturn(List.of(answered));

        List<SurveyService.CampaignDto> list = service.myActiveCampaigns(7L);

        assertTrue(list.get(0).answered());
        assertFalse(list.get(1).answered());
    }

    @Test
    void 必須設問が未選択なら設問名付きエラーになる() {
        when(campaignMapper.selectById(10L)).thenReturn(campaign(10L));

        BusinessException e = assertThrows(BusinessException.class, () ->
                service.submitAnswers(7L, 10L, true, List.of(
                        new SurveyService.AnswerInput("q1", null, null, "PUBLIC"))));

        assertEquals("error.survey.answerRequiredForQuestion", e.getMessageKey());
        assertEquals("満足度", e.getArgs()[0]);
    }

    @Test
    void 同一設問の重複送信はエラーになる() {
        when(campaignMapper.selectById(10L)).thenReturn(campaign(10L));

        BusinessException e = assertThrows(BusinessException.class, () ->
                service.submitAnswers(7L, 10L, true, List.of(
                        new SurveyService.AnswerInput("q1", 3, null, "PUBLIC"),
                        new SurveyService.AnswerInput("q1", 4, null, "PUBLIC"))));

        assertEquals("error.survey.duplicateQuestionKey", e.getMessageKey());
    }
}
