package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.constant.StatusConstants;
import com.ses.config.AiConfig;
import com.ses.dto.ai.MatchResultDto;
import com.ses.dto.ai.MatchScore;
import com.ses.dto.resume.ParsedResumeDto;
import com.ses.entity.BpAvailability;
import com.ses.entity.Engineer;
import com.ses.entity.EngineerSkill;
import com.ses.entity.Project;
import com.ses.entity.ProjectSkill;
import com.ses.entity.SkillTag;
import com.ses.mapper.BpAvailabilityMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.mapper.EngineerSkillMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProjectSkillMapper;
import com.ses.mapper.SkillTagMapper;
import com.ses.service.DocumentGridExtractor;
import com.ses.service.ai.AiExecutionGateway;
import com.ses.service.ai.AiGatewayResult;
import com.ses.service.ai.AiMatchingExplanationExecutor;
import com.ses.service.ai.AiMatchingScopeGuard;
import com.ses.service.ai.AiMatchingService;
import com.ses.service.ai.MatchScoreCalculator;
import com.ses.service.ai.ResumeParseService;
import com.ses.service.ai.copilot.CopilotExecutionContext;
import com.ses.service.resume.parse.ResumeGridParser;
import com.ses.service.resume.parse.TextGridBuilder;
import com.ses.service.resume.parse.WorkbookGrid;
import com.ses.service.resume.parse.SkillVocabularyProvider;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * #724 AI-04／AI-05／AI-10 の回帰テスト。
 * 規則が常に土台で、AI は許可がある場合に説明・補完だけを重ねることを固定する。
 */
class AiRuleFirstMatchingResumeTest {

    private final CopilotExecutionContext context = mock(CopilotExecutionContext.class);
    private final AiExecutionGateway gateway = mock(AiExecutionGateway.class);

    // ---------- AI-05: 許可が無ければ gemini でも rule と同じ・外部送信0 ----------

    @Test
    void geminiでordinaryExternalSend全falseなら規則結果のまま外部送信しない() {
        AiConfig config = config("gemini", false, false);
        List<MatchResultDto> results = matchingService(config).findMatchingEngineers(10L, context);

        verify(gateway, never()).execute(any());
        assertThat(results).extracting(MatchResultDto::getScore).containsExactly(100, 80, 80, 70);
        assertThat(results).extracting(MatchResultDto::getEngineerName)
                .containsExactly("要員1", "要員3", "[BP] B.T", "要員2");
        assertThat(results).allSatisfy(r -> {
            assertThat(r.getAiExplanationAvailable()).isFalse();
            assertThat(r.getReason()).doesNotContain(GeminiMatchingServiceImpl.NO_AI_EXPLANATION_MARK);
        });
        // AI-10: 単価の理由3通り
        assertThat(results.get(0).getReason()).contains("単価レンジ内。");
        assertThat(results.get(1).getReason()).contains("単価レンジ外。");
        assertThat(results.get(3).getReason()).contains("単価未登録。").doesNotContain("単価レンジ外");
        // AI-10: BP備考（自由文）をそのまま表示しない
        assertThat(results.get(2).getSellingPoints())
                .contains("保有スキル: Java").doesNotContain("秘密の備考");
    }

    @Test
    void localProviderではordinaryExternalSendが有効でも外部送信しない() {
        for (String provider : List.of("rule", "mock")) {
            AiExecutionGateway gw = mock(AiExecutionGateway.class);
            List<MatchResultDto> results = matchingService(config(provider, true, true), gw)
                    .findMatchingEngineers(10L, context);
            verify(gw, never()).execute(any());
            assertThat(results).extracting(MatchResultDto::getScore).containsExactly(100, 80, 80, 70);
        }
    }

    // ---------- AI-04: AIはスコア・順位を変えない。失敗時は規則理由＋印 ----------

    @Test
    void AIがscore999や文字列を返しても表示スコアと順位は規則のまま() {
        for (String scoreJson : List.of("999", "\"999\"", "-5")) {
            AiExecutionGateway gw = mock(AiExecutionGateway.class);
            when(gw.execute(any())).thenReturn(new AiGatewayResult(
                    "{\"reason\":\"AI理由\",\"sellingPoints\":\"AIアピール\",\"score\":" + scoreJson + "}",
                    "t", null, ""));
            List<MatchResultDto> results = matchingService(config("gemini", true, false), gw)
                    .findMatchingEngineers(10L, context);
            assertThat(results).extracting(MatchResultDto::getScore).containsExactly(100, 80, 80, 70);
            assertThat(results).extracting(MatchResultDto::getEngineerName)
                    .containsExactly("要員1", "要員3", "[BP] B.T", "要員2");
            assertThat(results).allSatisfy(r -> {
                assertThat(r.getReason()).isEqualTo("AI理由");
                assertThat(r.getSellingPoints()).isEqualTo("AIアピール");
                assertThat(r.getAiExplanationAvailable()).isTrue();
            });
        }
    }

    @Test
    void 単価判定と矛盾するAI説明は採用せず規則理由へ倒す() {
        // #834 要員3（希望900,000円・案件上限700,000円）を「範囲内」と言う説明は棄却する。
        AiExecutionGateway gw = mock(AiExecutionGateway.class);
        org.mockito.ArgumentCaptor<com.ses.service.ai.AiGatewayRequest> captor =
                org.mockito.ArgumentCaptor.forClass(com.ses.service.ai.AiGatewayRequest.class);
        when(gw.execute(captor.capture())).thenReturn(new AiGatewayResult(
                "{\"reason\":\"希望単価は案件単価の範囲内に収まっています\","
                        + "\"sellingPoints\":\"AIアピール\"}", "t", null, ""));
        List<MatchResultDto> results = matchingService(config("gemini", true, false), gw)
                .findMatchingEngineers(10L, context);

        // 要員1・BP（レンジ内）はAI説明を採用し、要員3（レンジ外）は規則理由＋印になる。
        assertThat(results.get(0).getReason()).contains("範囲内に収まっています");
        assertThat(results.get(0).getAiExplanationAvailable()).isTrue();
        assertThat(results.get(1).getEngineerName()).isEqualTo("要員3");
        assertThat(results.get(1).getReason()).contains("単価レンジ外。")
                .endsWith(GeminiMatchingServiceImpl.NO_AI_EXPLANATION_MARK);
        assertThat(results.get(1).getAiExplanationAvailable()).isFalse();
        // 送信項目に規則判定の事実文（方向・差額）が入っている。
        assertThat(captor.getAllValues()).anySatisfy(request -> assertThat(
                String.valueOf(request.getAllowlistedFields().get("ruleScore.priceVerdict")))
                .contains("単価レンジ外").contains("900000円").contains("700000円")
                .contains("200000円上回る"));
        assertThat(captor.getAllValues()).allSatisfy(request -> assertThat(
                request.getTrustedInstruction()).contains("規則判定"));
    }

    @Test
    void AIが全て失敗したら件数順位理由は規則と同じで説明なしの印が付く() {
        List<MatchResultDto> ruleOnly = matchingService(config("gemini", false, false), mock(AiExecutionGateway.class))
                .findMatchingEngineers(10L, context);

        AiExecutionGateway gw = mock(AiExecutionGateway.class);
        when(gw.execute(any())).thenThrow(new RuntimeException("provider down"));
        List<MatchResultDto> results = matchingService(config("gemini", true, false), gw)
                .findMatchingEngineers(10L, context);

        assertThat(results).hasSameSizeAs(ruleOnly);
        for (int i = 0; i < results.size(); i++) {
            assertThat(results.get(i).getScore()).isEqualTo(ruleOnly.get(i).getScore());
            assertThat(results.get(i).getEngineerName()).isEqualTo(ruleOnly.get(i).getEngineerName());
            assertThat(results.get(i).getReason())
                    .isEqualTo(ruleOnly.get(i).getReason() + GeminiMatchingServiceImpl.NO_AI_EXPLANATION_MARK);
            assertThat(results.get(i).getSellingPoints()).isEqualTo(ruleOnly.get(i).getSellingPoints());
            assertThat(results.get(i).getAiExplanationAvailable()).isFalse();
        }
    }

    @Test
    void AI応答に理由が無ければ規則理由に印を付ける() {
        AiExecutionGateway gw = mock(AiExecutionGateway.class);
        when(gw.execute(any())).thenReturn(new AiGatewayResult(
                "{\"sellingPoints\":\"だけ\",\"score\":999}", "t", null, ""));
        List<MatchResultDto> results = matchingService(config("gemini", true, false), gw)
                .findMatchingEngineers(10L, context);
        assertThat(results.get(0).getScore()).isEqualTo(100);
        assertThat(results.get(0).getReason()).contains("必須スキル")
                .endsWith(GeminiMatchingServiceImpl.NO_AI_EXPLANATION_MARK);
        assertThat(results.get(0).getAiExplanationAvailable()).isFalse();
    }

    // ---------- AI-10: 単価理由の3ケース（文言） ----------

    @Test
    void 単価理由は範囲内範囲外未登録の3通り() {
        assertThat(priceReason(BigDecimal.valueOf(600_000))).contains("単価レンジ内。");
        assertThat(priceReason(BigDecimal.valueOf(900_000))).contains("単価レンジ外。");
        // 乖離1万円未満は減点0（priceScore=20）でも範囲外と表示する
        MatchScore smallGap = MatchScoreCalculator.calculate(Set.of(), Set.of(), Set.of(),
                BigDecimal.valueOf(500_000), BigDecimal.valueOf(700_000),
                BigDecimal.valueOf(705_000), null, null);
        assertThat(smallGap.getPriceScore()).isEqualTo(20);
        assertThat(RuleMatchingEngine.buildReason(smallGap, Set.of(), Map.of())).contains("単価レンジ外。");
        // 希望単価が空・案件レンジが空はどちらも未登録
        assertThat(priceReason(null)).contains("単価未登録。").doesNotContain("単価レンジ外");
        MatchScore noRange = MatchScoreCalculator.calculate(Set.of(), Set.of(), Set.of(),
                null, null, BigDecimal.valueOf(600_000), null, null);
        assertThat(RuleMatchingEngine.buildReason(noRange, Set.of(), Map.of())).contains("単価未登録。");
    }

    @Test
    void 状態値は定数で要員状態の正本と一致する() {
        assertThat(StatusConstants.ENGINEER_BENCH).isEqualTo("Bench");
        assertThat(StatusConstants.ENGINEER_PROPOSING).isEqualTo("提案中");
        assertThat(StatusConstants.PROJECT_RECRUITING).isEqualTo("募集中");
        assertThat(RuleMatchingEngine.BP_STATUS_PROPOSABLE)
                .isEqualTo(com.ses.service.portal.impl.PortalBpServiceImpl.AVAILABILITY_ACTIVE);
    }

    private String priceReason(BigDecimal expectedPrice) {
        MatchScore score = MatchScoreCalculator.calculate(Set.of(1L), Set.of(), Set.of(1L),
                BigDecimal.valueOf(500_000), BigDecimal.valueOf(700_000),
                expectedPrice, LocalDate.of(2026, 2, 1), LocalDate.of(2026, 1, 1));
        return RuleMatchingEngine.buildReason(score, Set.of(1L), Map.of(1L, "Java"));
    }

    // ---------- AI-05: スキルシート解析は常に規則、AIは許可時の補完だけ ----------

    @Test
    void geminiでingestResume許可が無ければ規則解析のまま外部送信しない() {
        ParsedResumeDto rule = ruleResume("規則 太郎", true);
        GeminiResumeParseServiceImpl service = resumeService(config("gemini", false, false), rule, gateway);
        ParsedResumeDto result = service.parse("スキルシート本文");
        verify(gateway, never()).execute(any());
        assertThat(result.getEngineer().getFullName()).isEqualTo("規則 太郎");
        assertThat(service.providerLabel()).isEqualTo(RuleBasedResumeParseServiceImpl.PROVIDER);
        assertThat(service.modelLabel()).isEqualTo(RuleBasedResumeParseServiceImpl.MODEL);
    }

    @Test
    void ingestResume許可時は規則で読めない項目だけをAIが補う() {
        AiExecutionGateway gw = mock(AiExecutionGateway.class);
        when(gw.execute(any())).thenReturn(new AiGatewayResult("""
                {"engineer":{"fullName":"AI 太郎","nearestStation":"新宿"},
                 "skills":[{"name":"Java"}],
                 "careers":[{"projectName":"AI案件","techStack":"Java"}],
                 "warnings":[]}
                """, "t", null, ""));
        // 規則は氏名だけ読めて、スキル・経歴・最寄り駅が空
        ParsedResumeDto rule = ruleResume("規則 太郎", false);
        GeminiResumeParseServiceImpl service = resumeService(config("gemini", false, true), rule, gw);
        ParsedResumeDto result = service.parse("スキルシート本文");
        // 規則が読めた値は上書きしない。空の項目だけ補う
        assertThat(result.getEngineer().getFullName()).isEqualTo("規則 太郎");
        assertThat(result.getEngineer().getNearestStation()).isEqualTo("新宿");
        assertThat(result.getSkills()).extracting(ParsedResumeDto.SkillPart::getName).containsExactly("Java");
        assertThat(result.getCareers()).extracting(ParsedResumeDto.CareerPart::getProjectName)
                .containsExactly("AI案件");
        assertThat(result.getWarnings().get(0)).contains("AI 解析で補いました");
        assertThat(service.providerLabel()).isNull();
        // AIが補った項目には確認必須の推定注記が付き、確定チェックが効く
        assertThat(result.getEngineer().getNotes())
                .anySatisfy(note -> {
                    assertThat(note.getField()).isEqualTo("nearestStation");
                    assertThat(note.needsConfirmation()).isTrue();
                    assertThat(note.getConfirmed()).isNull();
                });
        assertThat(result.getSkills().get(0).getNotes())
                .allSatisfy(note -> assertThat(note.needsConfirmation()).isTrue());
        assertThat(result.getCareers().get(0).getNotes())
                .allSatisfy(note -> assertThat(note.needsConfirmation()).isTrue());
        // 規則が読めた氏名にはAI注記を付けない
        assertThat(result.getEngineer().getNotes())
                .noneSatisfy(note -> assertThat(note.getField()).isEqualTo("fullName"));
    }

    /** #1185: 表の形で読めてもスキル等が空なら、許可がある時は AI で補う。 */
    @Test
    void 表形式で読めてもスキルが空ならAIで補う() {
        AiExecutionGateway gw = mock(AiExecutionGateway.class);
        when(gw.execute(any())).thenReturn(new AiGatewayResult("""
                {"engineer":{"fullNameKana":"ミホン ハナエ"},
                 "skills":[{"name":"AWS"},{"name":"SQL"},{"name":"Java"}],
                 "careers":[{"projectName":"AI案件"}],
                 "warnings":[]}
                """, "t", null, ""));
        // 規則は氏名だけ読めて、ふりがな・スキル・経歴が空（表形式 PDF の再現）
        ParsedResumeDto rule = ruleResume("見本 花江", false);
        rule.getWarnings().add("スキルを読み取れませんでした。確認画面で入力してください");
        DocumentGridExtractor extractor = mock(DocumentGridExtractor.class);
        WorkbookGrid grid = TextGridBuilder.build("氏名\t見本 花江");
        when(extractor.extractGrid("resume2.pdf", "pdf")).thenReturn(Optional.of(grid));
        ResumeGridParser gridParser = mock(ResumeGridParser.class);
        when(gridParser.parse(any(), any())).thenReturn(rule);
        GeminiResumeParseServiceImpl service = new GeminiResumeParseServiceImpl(
                extractor, gridParser, mock(SkillVocabularyProvider.class),
                gw, config("gemini", false, true), new ObjectMapper()
                        .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()));

        var document = service.parseDocument("resume2.pdf", "pdf").orElseThrow();

        assertThat(document.parsed().getEngineer().getFullName()).isEqualTo("見本 花江");
        assertThat(document.parsed().getEngineer().getFullNameKana()).isEqualTo("ミホン ハナエ");
        assertThat(document.parsed().getSkills())
                .extracting(ParsedResumeDto.SkillPart::getName)
                .containsExactly("AWS", "SQL", "Java");
        assertThat(document.parsed().getWarnings().get(0)).contains("AI 解析で補いました");
        assertThat(service.providerLabel()).isNull();
    }

    /** #1185: 許可が無ければ表形式でも外部送信せず、空き項目の警告を残す。 */
    @Test
    void 表形式でスキルが空でも許可が無ければ外部送信しない() {
        ParsedResumeDto rule = ruleResume("見本 花江", false);
        rule.getWarnings().add("スキルを読み取れませんでした。確認画面で入力してください");
        DocumentGridExtractor extractor = mock(DocumentGridExtractor.class);
        WorkbookGrid grid = TextGridBuilder.build("氏名\t見本 花江");
        when(extractor.extractGrid("resume2.pdf", "pdf")).thenReturn(Optional.of(grid));
        ResumeGridParser gridParser = mock(ResumeGridParser.class);
        when(gridParser.parse(any(), any())).thenReturn(rule);
        GeminiResumeParseServiceImpl service = new GeminiResumeParseServiceImpl(
                extractor, gridParser, mock(SkillVocabularyProvider.class),
                gateway, config("gemini", false, false), new ObjectMapper());

        var document = service.parseDocument("resume2.pdf", "pdf").orElseThrow();

        verify(gateway, never()).execute(any());
        assertThat(document.parsed().getWarnings())
                .anyMatch(w -> w.contains("スキルを読み取れませんでした"));
        assertThat(service.providerLabel()).isEqualTo(RuleBasedResumeParseServiceImpl.PROVIDER);
    }

    @Test
    void ingestResume許可時でもAI失敗なら規則結果を返す() {
        AiExecutionGateway gw = mock(AiExecutionGateway.class);
        when(gw.execute(any())).thenThrow(new RuntimeException("provider down"));
        GeminiResumeParseServiceImpl service =
                resumeService(config("gemini", false, true), ruleResume("規則 太郎", true), gw);
        ParsedResumeDto result = service.parse("スキルシート本文");
        assertThat(result.getEngineer().getFullName()).isEqualTo("規則 太郎");
        assertThat(result.getWarnings().get(0)).contains("AI 解析に失敗");
        assertThat(service.providerLabel()).isEqualTo(RuleBasedResumeParseServiceImpl.PROVIDER);
    }

    // ---------- AI-05: bean切替えは AiTextService だけ（matching/resumeは常に1つ） ----------

    @Test
    void providerによらずmatchingとresumeのbeanは常に1つ() {
        for (String provider : List.of("gemini", "openai-compatible", "rule", "mock", "unknown")) {
            AiConfig config = config(provider, false, false);
            new ApplicationContextRunner()
                    .withUserConfiguration(GeminiMatchingServiceImpl.class, RuleMatchingEngine.class,
                            GeminiResumeParseServiceImpl.class, AiMatchingExplanationExecutor.class)
                    .withBean(AiConfig.class, () -> config)
                    .withBean(ObjectMapper.class, ObjectMapper::new)
                    .withBean(AiMatchingScopeGuard.class, () -> mock(AiMatchingScopeGuard.class))
                    .withBean(AiExecutionGateway.class, () -> mock(AiExecutionGateway.class))
                    .withBean(EngineerMapper.class, () -> mock(EngineerMapper.class))
                    .withBean(ProjectMapper.class, () -> mock(ProjectMapper.class))
                    .withBean(EngineerSkillMapper.class, () -> mock(EngineerSkillMapper.class))
                    .withBean(ProjectSkillMapper.class, () -> mock(ProjectSkillMapper.class))
                    .withBean(SkillTagMapper.class, () -> mock(SkillTagMapper.class))
                    .withBean(BpAvailabilityMapper.class, () -> mock(BpAvailabilityMapper.class))
                    .withBean(com.ses.mapper.CustomerMapper.class,
                            () -> mock(com.ses.mapper.CustomerMapper.class))
                    .withBean(DocumentGridExtractor.class, () -> mock(DocumentGridExtractor.class))
                    .withBean(ResumeGridParser.class, () -> mock(ResumeGridParser.class))
                    .withBean(SkillVocabularyProvider.class, () -> mock(SkillVocabularyProvider.class))
                    .run(ctx -> {
                        assertThat(ctx).hasNotFailed();
                        assertThat(ctx.getBeansOfType(AiMatchingService.class)).hasSize(1);
                        assertThat(ctx.getBeansOfType(ResumeParseService.class)).hasSize(1);
                    });
        }
    }

    // ---------- fixtures ----------

    private AiConfig config(String provider, boolean matching, boolean ingestResume) {
        AiConfig config = new AiConfig();
        config.setEnabled(true);
        config.setProvider(provider);
        config.getOrdinaryExternalSend().setEnabled(matching || ingestResume);
        config.getOrdinaryExternalSend().setMatching(matching);
        config.getOrdinaryExternalSend().setIngestResume(ingestResume);
        return config;
    }

    private GeminiMatchingServiceImpl matchingService(AiConfig config) {
        return matchingService(config, gateway);
    }

    private GeminiMatchingServiceImpl matchingService(AiConfig config, AiExecutionGateway gw) {
        EngineerMapper engineerMapper = mock(EngineerMapper.class);
        ProjectMapper projectMapper = mock(ProjectMapper.class);
        EngineerSkillMapper engineerSkillMapper = mock(EngineerSkillMapper.class);
        ProjectSkillMapper projectSkillMapper = mock(ProjectSkillMapper.class);
        SkillTagMapper skillTagMapper = mock(SkillTagMapper.class);
        BpAvailabilityMapper bpMapper = mock(BpAvailabilityMapper.class);
        AiMatchingScopeGuard guard = mock(AiMatchingScopeGuard.class);

        Project project = new Project();
        project.setId(10L);
        project.setLegalEntityId(7L);
        project.setUnitPriceMin(BigDecimal.valueOf(500_000));
        project.setUnitPriceMax(BigDecimal.valueOf(700_000));
        project.setStartDate(LocalDate.of(2026, 2, 1));
        when(projectMapper.selectById(10L)).thenReturn(project);

        ProjectSkill must = new ProjectSkill();
        must.setProjectId(10L);
        must.setSkillId(1L);
        must.setIsMust(1);
        ProjectSkill nice = new ProjectSkill();
        nice.setProjectId(10L);
        nice.setSkillId(2L);
        nice.setIsMust(0);
        when(projectSkillMapper.selectList(any())).thenReturn(List.of(must, nice));

        Engineer e1 = engineer(1L, "要員1", StatusConstants.ENGINEER_BENCH, 600_000L);
        Engineer e2 = engineer(2L, "要員2", StatusConstants.ENGINEER_PROPOSING, null);
        Engineer e3 = engineer(3L, "要員3", StatusConstants.ENGINEER_BENCH, 900_000L);
        when(engineerMapper.selectList(any())).thenReturn(List.of(e1, e2, e3));
        when(engineerSkillMapper.selectList(any())).thenReturn(List.of(
                engineerSkill(1L, 1L, 5), engineerSkill(1L, 2L, 3),
                engineerSkill(2L, 1L, 4),
                engineerSkill(3L, 1L, 6), engineerSkill(3L, 2L, 2)));

        SkillTag java = new SkillTag();
        java.setId(1L);
        java.setSkillName("Java");
        SkillTag aws = new SkillTag();
        aws.setId(2L);
        aws.setSkillName("AWS");
        when(skillTagMapper.selectList(any())).thenReturn(List.of(java, aws));

        BpAvailability bp = new BpAvailability();
        bp.setId(50L);
        bp.setLegalEntityId(7L);
        bp.setStatus(RuleMatchingEngine.BP_STATUS_PROPOSABLE);
        bp.setInitialName("B.T");
        bp.setSkillsJson("[\"java\"]");
        bp.setRemarks("秘密の備考");
        bp.setUnitPrice(650_000L);
        bp.setAvailableFrom(LocalDate.of(2026, 1, 15));
        when(bpMapper.selectList(any())).thenReturn(List.of(bp));

        when(guard.allowsProject(10L, context)).thenReturn(true);
        when(guard.sameLegalEntity(7L, context)).thenReturn(true);
        when(guard.allowedEngineerIds(context)).thenReturn(null);
        when(guard.allowsBp(any(), any(), any())).thenReturn(true);

        RuleMatchingEngine engine = new RuleMatchingEngine(engineerMapper, projectMapper,
                engineerSkillMapper, projectSkillMapper, skillTagMapper, bpMapper,
                new ObjectMapper(), guard, org.mockito.Mockito.mock(com.ses.mapper.CustomerMapper.class));
        return new GeminiMatchingServiceImpl(engine, guard, gw, config, new ObjectMapper(),
                new AiMatchingExplanationExecutor(config));
    }

    private Engineer engineer(Long id, String name, String status, Long price) {
        Engineer e = new Engineer();
        e.setId(id);
        e.setFullName(name);
        e.setStatus(status);
        e.setLegalEntityId(7L);
        e.setExpectedUnitPrice(price == null ? null : BigDecimal.valueOf(price));
        e.setAvailableDate(LocalDate.of(2026, 1, 1));
        return e;
    }

    private EngineerSkill engineerSkill(Long engineerId, Long skillId, int years) {
        EngineerSkill s = new EngineerSkill();
        s.setEngineerId(engineerId);
        s.setSkillId(skillId);
        s.setExperienceYears(years);
        return s;
    }

    private ParsedResumeDto ruleResume(String name, boolean withSkillsAndCareers) {
        ParsedResumeDto dto = new ParsedResumeDto();
        ParsedResumeDto.EngineerPart engineer = new ParsedResumeDto.EngineerPart();
        engineer.setFullName(name);
        dto.setEngineer(engineer);
        dto.setSkills(new ArrayList<>());
        dto.setCareers(new ArrayList<>());
        if (withSkillsAndCareers) {
            ParsedResumeDto.SkillPart skill = new ParsedResumeDto.SkillPart();
            skill.setName("Java");
            dto.getSkills().add(skill);
            ParsedResumeDto.CareerPart career = new ParsedResumeDto.CareerPart();
            career.setProjectName("規則案件");
            dto.getCareers().add(career);
        }
        dto.setWarnings(new ArrayList<>());
        return dto;
    }

    private GeminiResumeParseServiceImpl resumeService(AiConfig config, ParsedResumeDto ruleResult,
                                                       AiExecutionGateway gw) {
        ResumeGridParser gridParser = mock(ResumeGridParser.class);
        when(gridParser.parse(any(), any())).thenReturn(ruleResult);
        return new GeminiResumeParseServiceImpl(
                mock(DocumentGridExtractor.class), gridParser, mock(SkillVocabularyProvider.class),
                gw, config, new ObjectMapper()
                        .registerModule(new com.fasterxml.jackson.datatype.jsr310.JavaTimeModule()));
    }
}
