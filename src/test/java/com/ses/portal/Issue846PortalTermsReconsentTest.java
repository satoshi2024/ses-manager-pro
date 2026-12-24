package com.ses.portal;

import com.ses.common.exception.BusinessException;
import com.ses.common.exception.SafeErrorPolicy;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.ResourceBundleMessageSource;
import org.springframework.context.support.StaticMessageSource;
import org.thymeleaf.context.Context;
import org.thymeleaf.context.IExpressionContext;
import org.thymeleaf.linkbuilder.StandardLinkBuilder;
import org.thymeleaf.spring6.SpringTemplateEngine;
import org.thymeleaf.templatemode.TemplateMode;
import org.thymeleaf.templateresolver.ClassLoaderTemplateResolver;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #846 利用規約改定後に再同意できない問題の回帰テスト。
 * terms.html の script に th:inline が無く版番号が常に '1' 送信されていたことと、
 * 版不一致メッセージの {0} が「入力値」に置換されていたことを固定する。
 * 同型の th:inline 欠落が他テンプレートに残っていないことも横掃する。
 */
class Issue846PortalTermsReconsentTest {

    private static SpringTemplateEngine engine;

    @BeforeAll
    static void createEngine() {
        ClassLoaderTemplateResolver resolver = new ClassLoaderTemplateResolver();
        resolver.setPrefix("templates/");
        resolver.setSuffix(".html");
        resolver.setTemplateMode(TemplateMode.HTML);
        resolver.setCharacterEncoding("UTF-8");
        resolver.setCacheable(false);
        StaticMessageSource messages = new StaticMessageSource();
        messages.setUseCodeAsDefaultMessage(true);
        engine = new SpringTemplateEngine();
        engine.setTemplateResolver(resolver);
        engine.setTemplateEngineMessageSource(messages);
        engine.setLinkBuilder(new StandardLinkBuilder() {
            @Override
            protected String computeContextPath(IExpressionContext context, String base,
                                                Map<String, Object> parameters) {
                return "";
            }
        });
    }

    private static String render(String template, Map<String, Object> variables) {
        Context context = new Context(Locale.JAPANESE, variables);
        return engine.process(template, context);
    }

    @Test
    void 改定後の版番号が同意リクエストへそのまま渡る() {
        String html = render("portal/terms", Map.of("termsVersion", "2"));
        // th:inline が効いていれば実版番号 '2' が埋め込まれ、原型リテラル '1' は残らない
        assertThat(html).contains("termsVersion: \"2\"");
        assertThat(html).doesNotContain("termsVersion: /*[[");
    }

    @Test
    void ログイン画面の戻り先URLも実値が埋め込まれる() {
        java.util.Map<String, Object> param = new java.util.HashMap<>();
        param.put("accepted", null);
        param.put("passwordReset", null);
        String html = render("portal/login",
                Map.of("returnUrl", "/portal/customer", "param", param));
        assertThat(html).contains("returnUrl: \"\\/portal\\/customer\"");
    }

    @Test
    void 請求書印刷画面の請求IDも実値が埋め込まれる() {
        String html = render("invoice/print", Map.of("invoiceId", 42L));
        assertThat(html).contains("const invoiceId = 42;");
    }

    @Test
    void 全テンプレートでinline式のあるscriptにthInlineが付いている() throws IOException {
        Path templates = Path.of("src/main/resources/templates");
        Pattern script = Pattern.compile("<script([^>]*)>(.*?)</script>", Pattern.DOTALL);
        List<String> violations = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(templates)) {
            for (Path file : walk.filter(p -> p.toString().endsWith(".html")).toList()) {
                String text = Files.readString(file, StandardCharsets.UTF_8);
                Matcher matcher = script.matcher(text);
                while (matcher.find()) {
                    String attrs = matcher.group(1);
                    String body = matcher.group(2);
                    boolean hasInlineExpr = body.contains("/*[[")
                            || body.contains("[[${") || body.contains("[[#{");
                    if (hasInlineExpr && !attrs.contains("th:inline")) {
                        int line = (int) text.substring(0, matcher.start()).chars()
                                .filter(c -> c == '\n').count() + 1;
                        violations.add(file + ":" + line);
                    }
                }
            }
        }
        assertThat(violations).isEmpty();
    }

    @Test
    void 版不一致メッセージに最新版番号が表示される() {
        String message = resolve(BusinessException.of(
                409, "error.portal.terms.versionMismatch", "2"), Locale.JAPANESE);
        assertThat(message).contains("最新の規約 2 を表示します");
        assertThat(message).doesNotContain("入力値");
    }

    @Test
    void 版発行拒否メッセージにも現行版番号が表示される() {
        String message = resolve(BusinessException.of(
                409, "error.portal.admin.termsVersionNotNewer", "2"), Locale.JAPANESE);
        assertThat(message).contains("現行の版 2 より");
        assertThat(message).doesNotContain("入力値");
    }

    @Test
    void 数字でない版番号は従来どおり入力値に置き換わる() {
        for (String bad : new String[]{"2; evil@example.com", "v2", " 2", "12345678901"}) {
            String message = resolve(BusinessException.of(
                    409, "error.portal.terms.versionMismatch", bad), Locale.JAPANESE);
            assertThat(message).contains("最新の規約 入力値 を表示します");
            assertThat(message).doesNotContain(bad);
        }
    }

    private static String resolve(BusinessException e, Locale locale) {
        ResourceBundleMessageSource source = new ResourceBundleMessageSource();
        source.setBasename("messages");
        source.setDefaultEncoding("UTF-8");
        source.setFallbackToSystemLocale(false);
        source.setUseCodeAsDefaultMessage(true);
        return SafeErrorPolicy.resolveBusinessMessage(e, source, locale);
    }
}
