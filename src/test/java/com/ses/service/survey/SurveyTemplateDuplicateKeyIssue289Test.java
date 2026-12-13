package com.ses.service.survey;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.SurveyTemplate;
import com.ses.mapper.SurveyTemplateMapper;
import com.ses.service.survey.impl.SurveyServiceImpl;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 既存と同じテンプレートキーで作成すると一意制約違反の500になる問題（#289）の回帰テスト。
 * 事前確認で見つかる場合も、競合で insert が一意制約違反になる場合も、
 * 409 の業務エラー（error.survey.duplicateTemplateKey）になることを検証する。
 */
@ExtendWith(MockitoExtension.class)
class SurveyTemplateDuplicateKeyIssue289Test {

    @Mock private SurveyTemplateMapper templateMapper;

    @InjectMocks
    private SurveyServiceImpl service;

    private final List<SurveyService.QuestionDef> questions =
            List.of(new SurveyService.QuestionDef("q1", "満足度", "SCALE1_5", false));

    @BeforeEach
    void setUp() {
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("admin", null,
                        List.of(new SimpleGrantedAuthority("ROLE_管理者"))));
        ReflectionTestUtils.setField(service, "objectMapper", new ObjectMapper());
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void 既存キーでの作成は409の業務エラーになりinsertしない() {
        when(templateMapper.selectCount(any())).thenReturn(1L);

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.createTemplate("qa5-template-1", "タイトル", "", questions));

        assertEquals(409, e.getCode());
        assertEquals("error.survey.duplicateTemplateKey", e.getMessageKey());
        verify(templateMapper, never()).insert(any(SurveyTemplate.class));
    }

    @Test
    void 競合で一意制約違反になっても409の業務エラーになる() {
        when(templateMapper.selectCount(any())).thenReturn(0L);
        when(templateMapper.insert(any(SurveyTemplate.class)))
                .thenThrow(new DuplicateKeyException("uk_survey_template_key"));

        BusinessException e = assertThrows(BusinessException.class,
                () -> service.createTemplate("qa5-template-1", "タイトル", "", questions));

        assertEquals(409, e.getCode());
        assertEquals("error.survey.duplicateTemplateKey", e.getMessageKey());
    }
}
