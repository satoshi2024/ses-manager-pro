package com.ses.service.survey;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.entity.SurveyCampaign;
import com.ses.entity.SurveyResponse;
import com.ses.mapper.SurveyCampaignMapper;
import com.ses.mapper.SurveyResponseMapper;
import com.ses.service.survey.impl.SurveyServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #496: 回答済みサーベイの再表示でコメントが復元されず、再送信で既存コメントが
 * 消去される問題の回帰テスト。comment 未送信（null）は既存保持、空文字は明示クリア。
 */
@ExtendWith(MockitoExtension.class)
class MySurveyCommentRestoreIssue496Test {

    @Mock private SurveyCampaignMapper campaignMapper;
    @Mock private SurveyResponseMapper responseMapper;

    @InjectMocks
    private SurveyServiceImpl service;

    private SurveyCampaign campaign() {
        SurveyCampaign campaign = new SurveyCampaign();
        campaign.setId(10L);
        campaign.setTitle("パルスサーベイ");
        campaign.setStatus("ACTIVE");
        campaign.setTemplateSnapshotVersion(1);
        campaign.setTemplateSnapshotJson("[{\"key\":\"q1\",\"text\":\"満足度\",\"type\":\"SCALE1_5_COMMENT\",\"confidential\":false},"
                + "{\"key\":\"q2\",\"text\":\"困りごと\",\"type\":\"COMMENT\",\"confidential\":true}]");
        return campaign;
    }

    private SurveyResponse existing(String key, Integer value, String comment) {
        SurveyResponse response = new SurveyResponse();
        response.setId(100L);
        response.setCampaignId(10L);
        response.setEngineerId(7L);
        response.setQuestionKey(key);
        response.setAnswerValue(value);
        response.setComment(comment);
        response.setCommentVisibility("CONFIDENTIAL");
        response.setConsentFlag(1);
        return response;
    }

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(service, "objectMapper", new ObjectMapper());
        ReflectionTestUtils.setField(service, "clock", Clock.system(ZoneId.of("Asia/Tokyo")));
        when(campaignMapper.selectById(10L)).thenReturn(campaign());
    }

    @Test
    void 詳細は既存コメント本文を質問キーごとに返す() {
        when(responseMapper.selectList(any())).thenReturn(List.of(
                existing("q1", 4, "良い現場です"), existing("q2", null, "相談があります")));
        when(responseMapper.selectCount(any())).thenReturn(1L);

        SurveyService.MyCampaignDetail detail = service.myCampaignDetail(7L, 10L);

        assertEquals("良い現場です", detail.comments().get("q1"));
        assertEquals("相談があります", detail.comments().get("q2"));
        assertEquals(4, detail.answers().get("q1"));
    }

    @Test
    void コメント未送信の再送信では既存コメントを更新対象に含めない() {
        when(responseMapper.selectOne(any())).thenReturn(existing("q1", 4, "良い現場です"));

        service.submitAnswers(7L, 10L, true, List.of(
                new SurveyService.AnswerInput("q1", 5, null, "PUBLIC")));

        ArgumentCaptor<UpdateWrapper<SurveyResponse>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(responseMapper).update(any(), captor.capture());
        assertFalse(captor.getValue().getSqlSet().contains("comment"),
                "未送信時は comment / comment_visibility を更新しない: " + captor.getValue().getSqlSet());
    }

    @Test
    void 空文字の明示送信ではコメントをクリアする() {
        when(responseMapper.selectOne(any())).thenReturn(existing("q1", 4, "良い現場です"));

        service.submitAnswers(7L, 10L, true, List.of(
                new SurveyService.AnswerInput("q1", 5, "", "PUBLIC")));

        ArgumentCaptor<UpdateWrapper<SurveyResponse>> captor = ArgumentCaptor.forClass(UpdateWrapper.class);
        verify(responseMapper).update(any(), captor.capture());
        assertTrue(captor.getValue().getSqlSet().contains("comment="),
                "明示クリア時は comment を更新する: " + captor.getValue().getSqlSet());
        assertTrue(captor.getValue().getParamNameValuePairs().containsValue(null),
                "クリア値は NULL になる");
    }
}
