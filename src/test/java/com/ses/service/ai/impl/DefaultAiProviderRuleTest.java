package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.service.ai.AiMatchingService;
import com.ses.service.ai.AiTextService;
import com.ses.service.ai.ResumeParseService;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.core.env.MapPropertySource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/**
 * #724 AI-01: AI_PROVIDER 未指定（application.yml の既定）で起動した時の bean が
 * Rule 系（規則マッチング・外部送信なし）であることを確かめる。
 * AI-05 以降マッチング／スキルシート解析は provider 非依存の唯一実装
 * （規則が土台、AI は用途許可時のみ重ねる）で、local provider では外部送信しない。
 */
class DefaultAiProviderRuleTest {

    @Test
    void applicationYmlの既定providerはruleでbeanはRule系になる() throws Exception {
        String yml = Files.readString(Path.of("src/main/resources/application.yml"));
        Matcher matcher = Pattern.compile("(?m)^ai:\\R(?:.*\\R)*?  provider: (\\S+)\\s*$").matcher(yml);
        assertThat(matcher.find()).as("application.yml の ai.provider").isTrue();
        String defaultProvider = matcher.group(1);
        assertThat(defaultProvider).isEqualTo("rule");

        new ApplicationContextRunner()
                .withUserConfiguration(GeminiMatchingServiceImpl.class, RuleMatchingEngine.class,
                        RuleAiTextServiceImpl.class, GeminiResumeParseServiceImpl.class,
                        com.ses.service.ai.AiMatchingExplanationExecutor.class,
                        MockAiTextServiceImpl.class)
                .withInitializer(context -> {
                    context.getEnvironment().getPropertySources().addFirst(
                            new MapPropertySource("default-provider",
                                    Map.of("ai.provider", defaultProvider)));
                    var beanFactory = context.getBeanFactory();
                    beanFactory.registerSingleton("engineerMapper",
                            mock(com.ses.mapper.EngineerMapper.class));
                    beanFactory.registerSingleton("projectMapper",
                            mock(com.ses.mapper.ProjectMapper.class));
                    beanFactory.registerSingleton("engineerSkillMapper",
                            mock(com.ses.mapper.EngineerSkillMapper.class));
                    beanFactory.registerSingleton("projectSkillMapper",
                            mock(com.ses.mapper.ProjectSkillMapper.class));
                    beanFactory.registerSingleton("skillTagMapper",
                            mock(com.ses.mapper.SkillTagMapper.class));
                    beanFactory.registerSingleton("bpAvailabilityMapper",
                            mock(com.ses.mapper.BpAvailabilityMapper.class));
                    beanFactory.registerSingleton("customerMapper",
                            mock(com.ses.mapper.CustomerMapper.class));
                    beanFactory.registerSingleton("objectMapper", new ObjectMapper());
                    beanFactory.registerSingleton("matchingScopeGuard",
                            mock(com.ses.service.ai.AiMatchingScopeGuard.class));
                    beanFactory.registerSingleton("documentGridExtractor",
                            mock(com.ses.service.DocumentGridExtractor.class));
                    beanFactory.registerSingleton("resumeGridParser",
                            mock(com.ses.service.resume.parse.ResumeGridParser.class));
                    beanFactory.registerSingleton("skillVocabularyProvider",
                            mock(com.ses.service.resume.parse.SkillVocabularyProvider.class));
                    beanFactory.registerSingleton("aiConfig", new com.ses.config.AiConfig());
                    beanFactory.registerSingleton("aiExecutionGateway",
                            mock(com.ses.service.ai.AiExecutionGateway.class));
                })
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(AiMatchingService.class))
                            .isInstanceOf(GeminiMatchingServiceImpl.class);
                    assertThat(context.getBean(AiTextService.class))
                            .isInstanceOf(RuleAiTextServiceImpl.class);
                    assertThat(context.getBean(ResumeParseService.class))
                            .isInstanceOf(GeminiResumeParseServiceImpl.class);
                });
    }
}
