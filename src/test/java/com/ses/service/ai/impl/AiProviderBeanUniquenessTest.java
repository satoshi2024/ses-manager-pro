package com.ses.service.ai.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.config.AiConfig;
import com.ses.service.ai.AiMatchingService;
import com.ses.service.ai.AiTextService;
import com.ses.service.ai.copilot.CopilotConfigSnapshot;
import com.ses.service.ai.ProjectParseService;
import com.ses.service.ai.ResumeParseService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Constructor;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** provider値の大小文字・未設定・未知値によらず全AI実装が一意に解決する（外部I/Oなし）。 */
class AiProviderBeanUniquenessTest {
    private static final Class<?>[] IMPLEMENTATIONS = discoverImplementations();
    private static final Set<Class<?>> CONTRACTS = discoverContracts();

    @ParameterizedTest
    @ValueSource(strings = {"gemini", "GEMINI", "Gemini", "openai-compatible", "OPENAI-COMPATIBLE", "rule", "RULE", "mock", "MOCK",
            " gemini", "gemini ", " GEMINI ", " mock ", "", "unknown"})
    void providerごとに全AI契約を一意に解決する(String provider) {
        verifyUnique(provider);
    }

    @Test
    void provider未設定でも全AI契約を一意に解決する() {
        verifyUnique(null);
    }

    private void verifyUnique(String provider) {
        AiConfig config = new AiConfig();
        config.setProvider(provider);
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withUserConfiguration(IMPLEMENTATIONS)
                .withBean(AiConfig.class, () -> config)
                .withBean(ObjectMapper.class, ObjectMapper::new)
                .withInitializer(context -> {
                    Set<Class<?>> dependencies = new LinkedHashSet<>();
                    for (Class<?> implementation : IMPLEMENTATIONS) {
                        Constructor<?> constructor = Arrays.stream(implementation.getDeclaredConstructors())
                                .filter(c -> c.isAnnotationPresent(Autowired.class)).findFirst()
                                .orElseGet(() -> Arrays.stream(implementation.getDeclaredConstructors())
                                        .max(java.util.Comparator.comparingInt(Constructor::getParameterCount)).orElseThrow());
                        dependencies.addAll(Arrays.asList(constructor.getParameterTypes()));
                    }
                    dependencies.removeAll(CONTRACTS);
                    dependencies.remove(AiConfig.class);
                    dependencies.remove(ObjectMapper.class);
                    for (Class<?> dependency : dependencies) {
                        String name = dependency == RestTemplate.class ? "aiRestTemplate" : dependency.getName();
                        context.getBeanFactory().registerSingleton(name, mock(dependency));
                    }
                });
        if (provider != null) runner = runner.withInitializer(context -> context.getEnvironment().getPropertySources()
                .addFirst(new org.springframework.core.env.MapPropertySource("raw-provider",
                        java.util.Map.of("ai.provider", provider))));
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            for (Class<?> contract : CONTRACTS) {
                // #657 OpenAI互換はCopilot bounded送信を持たない。Copilot契約だけ0件（安全に無効）で、
                // 通常のAI契約はすべて一意に解決しなければならない。
                // #724 AI-07 JSONモード契約は外部provider（Gemini/OpenAI互換）だけが持ち、
                // local providerでは0件（gatewayは従来呼出し＋共通parser検査に倒れる）。
                boolean externalProvider = "gemini".equalsIgnoreCase(provider)
                        || "openai-compatible".equalsIgnoreCase(provider);
                int expected = "openai-compatible".equalsIgnoreCase(provider)
                        && contract == com.ses.service.ai.CopilotBoundedAiTextService.class ? 0
                        : !externalProvider
                        && contract == com.ses.service.ai.AiJsonModeTextService.class ? 0 : 1;
                assertThat(context.getBeansOfType(contract)).as(contract.getSimpleName()).hasSize(expected);
            }
            Class<?> textType = "gemini".equalsIgnoreCase(provider) ? GeminiTextServiceImpl.class
                    : "openai-compatible".equalsIgnoreCase(provider) ? OpenAiCompatibleTextServiceImpl.class
                    : "rule".equalsIgnoreCase(provider) ? RuleAiTextServiceImpl.class : MockAiTextServiceImpl.class;
            assertThat(context.getBean(AiTextService.class)).isInstanceOf(textType);
            if (provider != null) {
                assertThat(CopilotConfigSnapshot.capture(config, context.getBean(AiTextService.class)).configuredProvider())
                        .isEqualTo(provider.trim().toLowerCase(java.util.Locale.ROOT));
            }
            // #657 OpenAI互換はCopilot bounded送信を持たない（Copilotは安全に無効のまま）ため対象外。
            if (provider != null && !provider.isBlank() && !"unknown".equals(provider)
                    && !"openai-compatible".equalsIgnoreCase(provider)
                    && provider.equals(provider.trim())) {
                assertThat(CopilotConfigSnapshot.capture(config, context.getBean(AiTextService.class))
                        .hasBoundedIdentity()).isTrue();
            }
            Class<?> projectType = "gemini".equalsIgnoreCase(provider)
                    || "openai-compatible".equalsIgnoreCase(provider)
                    ? GeminiProjectParseServiceImpl.class : MockProjectParseServiceImpl.class;
            assertThat(context.getBean(ProjectParseService.class)).isInstanceOf(projectType);
        });
    }

    /** 全main sourceから条件付き実装を発見し、新しい契約の追加も自動的に対象にする。 */
    private static Class<?>[] discoverImplementations() {
        try (var files = java.nio.file.Files.walk(java.nio.file.Path.of("src/main/java"))) {
            java.util.List<Class<?>> found = new java.util.ArrayList<>();
            for (var file : files.filter(p -> p.toString().endsWith(".java")).sorted().toList()) {
                String source = java.nio.file.Files.readString(file);
                if (!source.contains("ai.provider") || !java.util.regex.Pattern.compile(
                        "@(?:[\\w.]+\\.)?ConditionalOn(?:Expression|Property)\\s*\\(").matcher(source).find()) continue;
                var pkg = java.util.regex.Pattern.compile("package\\s+([\\w.]+);").matcher(source);
                if (!pkg.find()) continue;
                String name = file.getFileName().toString().replace(".java", "");
                Class<?> type = Class.forName(pkg.group(1) + "." + name);
                if (!type.isInterface() && type.getInterfaces().length > 0) found.add(type);
            }
            assertThat(found).as("provider条件付き実装を機械的に発見する").isNotEmpty();
            return found.toArray(Class<?>[]::new);
        } catch (Exception ex) {
            throw new IllegalStateException("provider条件付き実装を列挙できません", ex);
        }
    }

    private static Set<Class<?>> discoverContracts() {
        Set<Class<?>> result = new LinkedHashSet<>();
        for (Class<?> implementation : IMPLEMENTATIONS) {
            for (Class<?> contract : implementation.getInterfaces()) addContract(contract, result);
        }
        return Set.copyOf(result);
    }

    private static void addContract(Class<?> contract, Set<Class<?>> result) {
        if (!contract.getPackageName().startsWith("com.ses.service")) return;
        result.add(contract);
        for (Class<?> parent : contract.getInterfaces()) addContract(parent, result);
    }
}
