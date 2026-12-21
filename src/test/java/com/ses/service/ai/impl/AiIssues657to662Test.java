package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.common.security.OutboundUrlGuard;
import com.ses.config.AiConfig;
import com.ses.entity.Engineer;
import com.ses.entity.Project;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProjectSkillMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.service.ai.AiExecutionGateway;
import com.ses.service.ai.AiGatewayRequest;
import com.ses.service.ai.AiGatewayResult;
import com.ses.service.ai.AiMatchingExplanationExecutor;
import com.ses.service.ai.AiMatchingScopeGuard;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #657〜#662。実APIは呼ばない（RestTemplate / gateway は mock）。 */
class AiIssues657to662Test {

    // ---- #657 OpenAI互換 ----

    private AiConfig openAiConfig() {
        AiConfig c = new AiConfig();
        c.setProvider("openai-compatible");
        c.setApiKey("test-key");
        c.setApiUrl("https://ai.example.com/v1/chat/completions");
        c.setAllowedHost("ai.example.com");
        c.setModel("some-model");
        return c;
    }

    @Test
    void openAi互換はchoicesの本文を返しCopilotBoundedを持たない() {
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class)))
                .thenReturn(org.springframework.http.ResponseEntity.ok(
                        "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"こんにちは\"}}]}"));
        var svc = new OpenAiCompatibleTextServiceImpl(openAiConfig(), rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class));
        assertThat(svc.generate("prompt")).isEqualTo("こんにちは");
        assertThat(svc.providerId()).isEqualTo("openai-compatible");
        assertThat(svc).isNotInstanceOf(com.ses.service.ai.CopilotBoundedAiTextService.class);
    }

    @Test
    void openAi互換は設定不足と許可ホスト不一致では送信しない() {
        RestTemplate rest = mock(RestTemplate.class);
        AiConfig missing = openAiConfig();
        missing.setAllowedHost(null);
        assertThatThrownBy(() -> new OpenAiCompatibleTextServiceImpl(missing, rest, new ObjectMapper(),
                new OutboundUrlGuard()).generate("p")).isInstanceOf(BusinessException.class);
        AiConfig mismatch = openAiConfig();
        mismatch.setAllowedHost("other.example.com");
        assertThatThrownBy(() -> new OpenAiCompatibleTextServiceImpl(mismatch, rest, new ObjectMapper(),
                new OutboundUrlGuard()).generate("p")).isInstanceOf(BusinessException.class);
        verify(rest, never()).postForEntity(anyString(), any(), eq(String.class));
    }

    @Test
    void openAi互換の404はモデル不可として返す() {
        RestTemplate rest = mock(RestTemplate.class);
        when(rest.postForEntity(anyString(), any(), eq(String.class))).thenThrow(
                HttpClientErrorException.create(HttpStatus.NOT_FOUND, "nf", HttpHeaders.EMPTY,
                        "secret-body".getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        var svc = new OpenAiCompatibleTextServiceImpl(openAiConfig(), rest, new ObjectMapper(),
                mock(OutboundUrlGuard.class));
        assertThatThrownBy(() -> svc.generate("p")).isInstanceOf(BusinessException.class)
                .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                        .isEqualTo("error.ai.modelUnavailable"));
    }

    @Test
    void openAi互換の本文が取れない応答は空文字の成功にしない() {
        // #657 空choices・content非文字列・空文字・非JSON・本文なし
        for (String body : List.of("{\"choices\":[]}", "{\"choices\":[{\"message\":{\"content\":123}}]}",
                "{\"choices\":[{\"message\":{\"content\":[{\"type\":\"text\"}]}}]}",
                "{\"choices\":[{\"message\":{\"content\":\"  \"}}]}", "{}", "<html>error</html>", "")) {
            RestTemplate rest = mock(RestTemplate.class);
            when(rest.postForEntity(anyString(), any(), eq(String.class)))
                    .thenReturn(org.springframework.http.ResponseEntity.ok(body));
            var svc = new OpenAiCompatibleTextServiceImpl(openAiConfig(), rest, new ObjectMapper(),
                    mock(OutboundUrlGuard.class));
            assertThatThrownBy(() -> svc.generate("p")).as(body).isInstanceOf(BusinessException.class)
                    .satisfies(e -> assertThat(((BusinessException) e).getMessageKey())
                            .isEqualTo("error.ai.parseError"));
        }
    }

    @Test
    void openAi互換の3xxは成功にしない() {
        // リダイレクト非追跡のため3xxがそのまま返る。本文がJSONらしくても送り先が違う。
        for (HttpStatus status : List.of(HttpStatus.MOVED_PERMANENTLY, HttpStatus.FOUND,
                HttpStatus.TEMPORARY_REDIRECT)) {
            RestTemplate rest = mock(RestTemplate.class);
            when(rest.postForEntity(anyString(), any(), eq(String.class))).thenReturn(
                    org.springframework.http.ResponseEntity.status(status)
                            .body("{\"choices\":[{\"message\":{\"content\":\"x\"}}]}"));
            var svc = new OpenAiCompatibleTextServiceImpl(openAiConfig(), rest, new ObjectMapper(),
                    mock(OutboundUrlGuard.class));
            assertThatThrownBy(() -> svc.generate("p")).as(status.toString())
                    .isInstanceOf(BusinessException.class)
                    .satisfies(e -> {
                        assertThat(((BusinessException) e).getCode()).isEqualTo(502);
                        assertThat(((BusinessException) e).getMessageKey()).isEqualTo("error.ai.unexpected");
                    });
        }
    }

    // ---- #658 呼び出し回数の上限 ----

    @Test
    void マッチングは候補が多くてもAI説明を既定上位5件までしか呼ばない() {
        EngineerMapper em = mock(EngineerMapper.class);
        ProjectMapper pm = mock(ProjectMapper.class);
        EngineerSkillMapper esm = mock(EngineerSkillMapper.class);
        ProjectSkillMapper psm = mock(ProjectSkillMapper.class);
        SkillTagMapper stm = mock(SkillTagMapper.class);
        AiMatchingScopeGuard guard = mock(AiMatchingScopeGuard.class);
        AiExecutionGateway gateway = mock(AiExecutionGateway.class);
        Engineer eng = new Engineer();
        eng.setId(1L);
        eng.setLegalEntityId(7L);
        when(em.selectById(1L)).thenReturn(eng);
        when(esm.selectDetailByEngineerId(1L)).thenReturn(List.of());
        List<Project> projects = new ArrayList<>();
        for (long i = 1; i <= 132; i++) {
            Project p = new Project();
            p.setId(i);
            p.setProjectName("案件" + i);
            p.setLegalEntityId(7L);
            projects.add(p);
        }
        when(pm.selectList(any())).thenReturn(projects);
        when(psm.selectList(any())).thenReturn(List.of());
        when(stm.selectList(any())).thenReturn(List.of());
        CopilotExecutionContext ctx = mock(CopilotExecutionContext.class);
        when(guard.allowsEngineer(1L, ctx)).thenReturn(true);
        when(guard.sameLegalEntity(7L, ctx)).thenReturn(true);
        when(guard.allowedProjectIds(ctx)).thenReturn(null);
        AtomicInteger calls = new AtomicInteger();
        when(gateway.execute(any())).thenAnswer(inv -> {
            // 1件失敗しても他の候補は残る
            if (calls.incrementAndGet() == 3) {
                throw new RuntimeException("provider down");
            }
            return new AiGatewayResult("{\"reason\":\"r\",\"sellingPoints\":\"s\",\"score\":80}",
                    "t", null, "");
        });
        // #724 AI-05: 規則エンジンで候補を決め、matching許可がある場合だけAI説明を重ねる。
        // AI-06: 説明はexecutor経由で既定上位5件・全体締切り・cache付き。
        AiConfig config = new AiConfig();
        config.setEnabled(true);
        config.setProvider("gemini");
        config.getOrdinaryExternalSend().setEnabled(true);
        config.getOrdinaryExternalSend().setMatching(true);
        var engine = new RuleMatchingEngine(em, pm, esm, psm, stm, mock(BpAvailabilityMapper.class),
                new ObjectMapper(), guard, mock(com.ses.mapper.CustomerMapper.class));
        var svc = new GeminiMatchingServiceImpl(engine, guard, gateway, config, new ObjectMapper(),
                new AiMatchingExplanationExecutor(config));
        var results = svc.findMatchingProjects(1L, ctx);
        // 候補は上位10件返し、AI説明は既定の上位5件だけ（#724 AI-06）。
        // 説明が付かない候補（失敗1件＋6件目以降）は規則の理由＋「AI の説明なし」になる。
        assertThat(results).hasSize(10);
        assertThat(calls.get()).isEqualTo(5);
        assertThat(results.stream().filter(r -> r.getReason() != null
                && r.getReason().contains(AiMatchingExplanationExecutor.NO_AI_EXPLANATION_MARKER)).count())
                .isEqualTo(6);
    }

    // ---- #659 イニシャル未登録 ----

    @Test
    void イニシャル未登録では氏名欄を省く指示になり項目名が出ない() {
        Engineer e = new Engineer();
        e.setFullName("山田 太郎");
        String instruction = ProposalDraftServiceImpl.proposalInstruction(e);
        assertThat(instruction).doesNotContain("initialName").doesNotContain("山田 太郎")
                .contains("省き");
        assertThat(ProposalDraftServiceImpl.stripFieldNames("弊社エンジニア（initialName）をご提案"))
                .isEqualTo("弊社エンジニアをご提案");
        e.setInitialName("Y.T");
        assertThat(ProposalDraftServiceImpl.proposalInstruction(e)).doesNotContain("initialName");
    }

    // ---- #660 経歴スキーマ ----

    @Test
    void スキルシート解析の指示に経歴の期間技術内容が含まれ結果が取り込まれる() {
        AiExecutionGateway gateway = mock(AiExecutionGateway.class);
        ArgumentCaptor<AiGatewayRequest> captor = ArgumentCaptor.forClass(AiGatewayRequest.class);
        when(gateway.execute(captor.capture())).thenReturn(new AiGatewayResult("""
                {"engineer":{"fullName":"氏名"},"skills":[],"warnings":[],"careers":[
                {"periodFrom":"2023-04-01","periodTo":"2026-11-30","projectName":"基幹刷新",
                 "clientIndustry":"金融","role":"PL","techStack":"Java, Spring Boot, AWS",
                 "description":"設計と開発","teamSize":8}]}
                """, "t", null, ""));
        // #724 AI-05: 規則解析が読めなかった項目を、ingest-resume許可がある場合にAIが補う。
        AiConfig config = new AiConfig();
        config.setEnabled(true);
        config.setProvider("gemini");
        config.getOrdinaryExternalSend().setEnabled(true);
        config.getOrdinaryExternalSend().setIngestResume(true);
        var gridParser = mock(com.ses.service.resume.parse.ResumeGridParser.class);
        var emptyRule = new com.ses.dto.resume.ParsedResumeDto();
        emptyRule.setEngineer(new com.ses.dto.resume.ParsedResumeDto.EngineerPart());
        emptyRule.setSkills(new ArrayList<>());
        emptyRule.setCareers(new ArrayList<>());
        emptyRule.setWarnings(new ArrayList<>());
        when(gridParser.parse(any(), any())).thenReturn(emptyRule);
        var vocabulary = mock(com.ses.service.resume.parse.SkillVocabularyProvider.class);
        var dto = new GeminiResumeParseServiceImpl(
                mock(com.ses.service.DocumentGridExtractor.class), gridParser, vocabulary,
                gateway, config, new ObjectMapper()
                        .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()))
                .parse("2023/04〜2026/11 基幹刷新 Java Spring Boot AWS");
        String instruction = captor.getValue().getTrustedInstruction();
        assertThat(instruction).contains("periodFrom", "periodTo", "techStack", "description",
                "teamSize", "YYYY-MM-DD");
        // #660 年月のみの終了は月末（1日にすると稼働月数が1か月短くなる）。うるう年の2月も明示する。
        assertThat(instruction).contains("開始 periodFrom はその月の1日", "終了 periodTo はその月の末日",
                "2026-11-30", "2024-02-29", "2025-02-28", "periodTo は null")
                .doesNotContain("年月のみの場合は1日とし", "\"periodTo\":\"2026-11-01\"");
        assertThat(dto.getCareers()).hasSize(1);
        assertThat(dto.getCareers().get(0).getPeriodFrom()).isEqualTo(LocalDate.of(2023, 4, 1));
        assertThat(dto.getCareers().get(0).getPeriodTo()).isEqualTo(LocalDate.of(2026, 11, 30));
        assertThat(dto.getCareers().get(0).getTechStack()).contains("Java");
        assertThat(dto.getCareers().get(0).getDescription()).isEqualTo("設計と開発");
    }

    // ---- #661 既定モデルとエラー分類 ----

    @Test
    void 既定モデルは提供終了モデルではなくエラー文言が原因で分かれる() {
        assertThat(GeminiTextServiceImpl.DEFAULT_MODEL).isEqualTo("gemini-3.5-flash");
        assertThat(GeminiTextServiceImpl.clientErrorMessageKey(404)).isEqualTo("error.ai.modelUnavailable");
        assertThat(GeminiTextServiceImpl.clientErrorMessageKey(401)).isEqualTo("error.ai.authError");
        assertThat(GeminiTextServiceImpl.clientErrorMessageKey(429)).isEqualTo("error.ai.quota");
        assertThat(GeminiTextServiceImpl.clientErrorMessageKey(400)).isEqualTo("error.ai.clientError");
        assertThat(GeminiTextServiceImpl.safeModelId("bad model\nkey")).isEqualTo("-");
    }
}
