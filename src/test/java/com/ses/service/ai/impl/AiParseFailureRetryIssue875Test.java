package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.exception.SafeErrorPolicy;
import com.ses.config.AiConfig;
import com.ses.dto.resume.ParsedResumeDto;
import com.ses.service.DocumentGridExtractor;
import com.ses.service.ai.AiExecutionGateway;
import com.ses.service.ai.AiGatewayRequest;
import com.ses.service.ai.AiGatewayResult;
import com.ses.service.resume.parse.ResumeGridParser;
import com.ses.service.resume.parse.SkillVocabularyProvider;
import com.ses.service.skillsheet.impl.GeminiBpAvailabilityParseServiceImpl;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #875 AI応答がJSONでも項目構成に合わない場合の失敗理由と再試行。
 * gatewayのassertJsonは解析失敗文言キー（error.ai.parseError）で落とし、
 * 取込3経路（案件・BP空き・履歴書）は1回だけ再送してから失敗／規則解析へ倒す。
 * 認証等の再送しても直らない失敗は再試行しない。
 */
class AiParseFailureRetryIssue875Test {

    private static BusinessException parseError() {
        return BusinessException.of(500, "error.ai.parseError");
    }

    private static AiGatewayResult result(String text) {
        return new AiGatewayResult(text, "trace", null, "prompt");
    }

    @Test
    void 解析失敗文言はSafeErrorPolicyを通りシステムエラーにならない() {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);

        String persisted = SafeErrorPolicy.persistedBusinessMessage(parseError(), source);

        assertThat(persisted).isEqualTo("AI応答の解析に失敗しました");
    }

    @Test
    void 案件取込は項目構成不一致でも1回再試行して成功する() {
        AiExecutionGateway gateway = mock(AiExecutionGateway.class);
        when(gateway.execute(any(AiGatewayRequest.class)))
                .thenThrow(parseError())
                .thenReturn(result("{\"project\":{\"name\":\"案件A\"},\"skills\":[],\"warnings\":[]}"));
        GeminiProjectParseServiceImpl service =
                new GeminiProjectParseServiceImpl(gateway, new ObjectMapper());

        var parsed = service.parse("案件メール本文");

        assertThat(parsed.getProject().getName()).isEqualTo("案件A");
        verify(gateway, times(2)).execute(any(AiGatewayRequest.class));
    }

    /** #1738: 許容値を伝えないと、AIが true を返してリモート可否が毎回未選択になる。 */
    @Test
    void 案件取込の指示は勤務形態の選べる値を伝える() {
        AiExecutionGateway gateway = mock(AiExecutionGateway.class);
        when(gateway.execute(any(AiGatewayRequest.class)))
                .thenReturn(result("{\"project\":{\"name\":\"案件A\",\"remoteAllowed\":\"ハイブリッド\"},\"skills\":[],\"warnings\":[]}"));

        var parsed = new GeminiProjectParseServiceImpl(gateway, new ObjectMapper()).parse("勤務形態: 一部リモート");

        org.mockito.ArgumentCaptor<AiGatewayRequest> request = org.mockito.ArgumentCaptor.forClass(AiGatewayRequest.class);
        verify(gateway).execute(request.capture());
        assertThat(request.getValue().getTrustedInstruction())
                .contains("\"フル出社\"", "\"フルリモート\"", "\"ハイブリッド\"", "true や false は使わない");
        assertThat(parsed.getProject().getRemoteAllowed()).isEqualTo("ハイブリッド");
    }

    @Test
    void 案件取込は再試行後も解析失敗ならaiFailedで認証失敗は再試行しない() {
        AiExecutionGateway gateway = mock(AiExecutionGateway.class);
        when(gateway.execute(any(AiGatewayRequest.class))).thenThrow(parseError());
        GeminiProjectParseServiceImpl service =
                new GeminiProjectParseServiceImpl(gateway, new ObjectMapper());

        assertThatThrownBy(() -> service.parse("案件メール本文"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getMessageKey())
                .isEqualTo("error.projectIngestion.aiFailed");
        verify(gateway, times(2)).execute(any(AiGatewayRequest.class));

        AiExecutionGateway authGateway = mock(AiExecutionGateway.class);
        when(authGateway.execute(any(AiGatewayRequest.class)))
                .thenThrow(BusinessException.of(401, "error.ai.authError"));
        GeminiProjectParseServiceImpl authService =
                new GeminiProjectParseServiceImpl(authGateway, new ObjectMapper());

        assertThatThrownBy(() -> authService.parse("案件メール本文"))
                .isInstanceOf(BusinessException.class)
                .extracting(e -> ((BusinessException) e).getCode()).isEqualTo(401);
        verify(authGateway, times(1)).execute(any(AiGatewayRequest.class));
    }

    @Test
    void BP空き取込は項目構成不一致でも1回再試行する() {
        AiExecutionGateway gateway = mock(AiExecutionGateway.class);
        when(gateway.execute(any(AiGatewayRequest.class)))
                .thenThrow(parseError())
                .thenReturn(result("{\"availability\":{\"initialName\":\"T.Y\"},\"warnings\":[]}"));
        GeminiBpAvailabilityParseServiceImpl service =
                new GeminiBpAvailabilityParseServiceImpl(gateway, new ObjectMapper());

        var parsed = service.parse("空き状況メール本文");

        assertThat(parsed.getAvailability().getInitialName()).isEqualTo("T.Y");
        verify(gateway, times(2)).execute(any(AiGatewayRequest.class));
    }

    /** #1188: 用途許可が false でも失敗にせず、規則解析の下書きで手入力に回す。 */
    @Test
    void 用途許可が無ければ案件とBP空きは外部送信せず手入力下書きを返す() {
        AiExecutionGateway gateway = mock(AiExecutionGateway.class);
        AiConfig config = new AiConfig();
        config.setEnabled(true);
        config.setProvider("gemini");
        config.getOrdinaryExternalSend().setEnabled(true);
        config.getOrdinaryExternalSend().setIngestProject(false);
        config.getOrdinaryExternalSend().setIngestBpAvailability(false);

        var project = new GeminiProjectParseServiceImpl(gateway, new ObjectMapper(), config)
                .parse("案件名：手入力案件\n勤務地：東京\n必須スキル：Java");
        assertThat(project.getProject().getName()).isEqualTo("手入力案件");

        var bp = new GeminiBpAvailabilityParseServiceImpl(gateway, new ObjectMapper(), config)
                .parse("イニシャル K.S、Java 6年、580,000円/月、2027年1月10日から稼働可");
        assertThat(bp.getAvailability().getInitialName()).isEqualTo("K.S");
        assertThat(bp.getAvailability().getUnitPrice()).isEqualTo(580_000L);

        verify(gateway, times(0)).execute(any(AiGatewayRequest.class));
    }

    @Test
    void 履歴書取込は項目構成不一致でも1回再試行してAI補完する() {
        AiExecutionGateway gateway = mock(AiExecutionGateway.class);
        when(gateway.execute(any(AiGatewayRequest.class)))
                .thenThrow(parseError())
                .thenReturn(result("{\"engineer\":{\"fullName\":\"山田太郎\"},\"skills\":[],"
                        + "\"careers\":[],\"warnings\":[]}"));
        ResumeGridParser gridParser = mock(ResumeGridParser.class);
        ParsedResumeDto ruleResult = new ParsedResumeDto();
        ruleResult.setEngineer(new ParsedResumeDto.EngineerPart());
        ruleResult.setSkills(new ArrayList<>());
        ruleResult.setCareers(new ArrayList<>());
        ruleResult.setWarnings(new ArrayList<>());
        when(gridParser.parse(any(), any())).thenReturn(ruleResult);
        AiConfig config = new AiConfig();
        config.setEnabled(true);
        config.setProvider("openai-compatible");
        config.getOrdinaryExternalSend().setEnabled(true);
        config.getOrdinaryExternalSend().setIngestResume(true);
        GeminiResumeParseServiceImpl service = new GeminiResumeParseServiceImpl(
                mock(DocumentGridExtractor.class), gridParser, mock(SkillVocabularyProvider.class),
                gateway, config, new ObjectMapper()
                        .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()));

        ParsedResumeDto parsed = service.parse("履歴書テキスト");

        assertThat(parsed.getEngineer().getFullName()).isEqualTo("山田太郎");
        verify(gateway, times(2)).execute(any(AiGatewayRequest.class));
        assertThat(List.of(parsed.getWarnings().get(0))).allMatch(w -> w.contains("AI 解析で補いました"));
    }
}
