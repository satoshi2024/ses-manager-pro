package com.ses.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverters;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;
import org.springframework.web.servlet.handler.SimpleUrlHandlerMapping;
import org.springframework.web.servlet.resource.ResourceHttpRequestHandler;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.CookieLocaleResolver;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Web MVC 設定クラス
 * 静的リソースハンドラー、エンコーディング設定、言語切替(i18n)機構を管理する
 */
@Configuration
public class WebConfig implements WebMvcConfigurer {

    /**
     * 静的リソースハンドラーの追加
     * /lib/** パスをクラスパスの静的リソースにマッピングする
     *
     * @param registry リソースハンドラーレジストリ
     */
    @Override
    public void addResourceHandlers(ResourceHandlerRegistry registry) {
        // ライブラリリソースのマッピング（CDNフォールバック用）
        registry.addResourceHandler("/lib/**")
                .addResourceLocations("classpath:/static/lib/");
    }

    /**
     * Web App Manifest の配信（#884）。
     *
     * <p>{@code .webmanifest} 拡張子は Servlet コンテナの MIME 表にも Spring の
     * {@code MediaTypeFactory}（mime.types）にも無く、通常の静的リソース配信では
     * {@code application/octet-stream} になってしまう。コンテンツネゴシエーションの
     * mediaType 設定は {@code ResourceHttpRequestHandler} へ伝播しないため、拡張子→
     * {@code application/manifest+json} の対応を明示した専用ハンドラを
     * {@code /manifest.webmanifest} だけに割り当てる（NF-04 OFF 時の遮断は
     * FeatureSwitchFilter、no-store 対象外の扱いは PwaNoStoreFilter の従来どおり）。</p>
     *
     * @return manifest 専用のハンドラマッピング
     */
    @Bean
    public SimpleUrlHandlerMapping manifestHandlerMapping() throws Exception {
        // 完全一致パターンでは PATH_WITHIN_HANDLER_MAPPING 属性が設定されず、
        // ResourceHttpRequestHandler が解決対象パスを得られないため、固定で与える。
        ResourceHttpRequestHandler handler = new ResourceHttpRequestHandler() {
            @Override
            public void handleRequest(HttpServletRequest request, HttpServletResponse response)
                    throws ServletException, IOException {
                request.setAttribute(HandlerMapping.PATH_WITHIN_HANDLER_MAPPING_ATTRIBUTE,
                        "manifest.webmanifest");
                super.handleRequest(request, response);
            }
        };
        handler.setLocations(List.of(new ClassPathResource("static/")));
        handler.setMediaTypes(Map.of("webmanifest",
                MediaType.parseMediaType("application/manifest+json")));
        handler.afterPropertiesSet();
        SimpleUrlHandlerMapping mapping = new SimpleUrlHandlerMapping();
        mapping.setUrlMap(Map.of("/manifest.webmanifest", handler));
        // Boot の静的リソース用マッピングより先に、この1パスだけを拾う。
        mapping.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return mapping;
    }

    /**
     * メッセージコンバーターの設定
     * デフォルトエンコーディングをUTF-8に設定（日本語文字化け防止）
     *
     * <p>Spring Framework 7 は {@code configureMessageConverters(List)} を削除予定にし、Spring Boot 4 の MVC の自動構成も
     * builder の形で converter を足す（List の形は空の list で呼ばれるだけになった）。Boot が足した converter にも
     * 効くように builder の形で設定する。</p>
     *
     * @param builder サーバー側コンバーターのbuilder
     */
    @Override
    public void configureMessageConverters(HttpMessageConverters.ServerBuilder builder) {
        // 文字列レスポンスのエンコーディングをUTF-8に設定
        builder.configureMessageConverters(converter -> {
            if (converter instanceof StringHttpMessageConverter stringConverter) {
                stringConverter.setDefaultCharset(StandardCharsets.UTF_8);
            }
        });
    }

    /**
     * Locale解決方式。Cookie(SES_LOCALE)に保存することで、ログイン前後・
     * セッション切れ・複数タブでも選択言語を維持する。
     * Bean名は "localeResolver" 固定（Spring Boot自動構成が参照するため）。
     *
     * @return CookieLocaleResolver Cookieベースのロケールリゾルバー
     */
    @Bean
    public LocaleResolver localeResolver() {
        CookieLocaleResolver resolver = new CookieLocaleResolver("SES_LOCALE");
        resolver.setDefaultLocale(Locale.JAPANESE);
        resolver.setCookieMaxAge(Duration.ofDays(365));
        return resolver;
    }

    /**
     * "lang" クエリパラメータ(?lang=ja|en|zh-CN|ko)によるロケール切替インターセプター
     *
     * @return LocaleChangeInterceptor ロケール変更インターセプター
     */
    @Bean
    public LocaleChangeInterceptor localeChangeInterceptor() {
        LocaleChangeInterceptor interceptor = new LocaleChangeInterceptor();
        interceptor.setParamName("lang");
        interceptor.setIgnoreInvalidLocale(true); // 不正値で500にしない
        return interceptor;
    }

    /**
     * ロケール切替インターセプターの登録
     * 静的リソース・APIは "lang" パラメータによる書き換え対象から除外する
     * (Locale解決自体はCookie経由で全リクエストに対して行われる)
     *
     * @param registry インターセプターレジストリ
     */
    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(localeChangeInterceptor())
                .excludePathPatterns("/js/**", "/css/**", "/lib/**", "/img/**", "/api/**");
        // 管理の変更の直前の確認（prod の LOCAL の方式。ENT-AUTH-F1 裁定7）
        registry.addInterceptor(new PrivilegedOperationStepUpInterceptor(privilegedSessionPolicy))
                .addPathPatterns(PrivilegedOperationStepUpInterceptor.PATHS);
    }

    /** 判定の部品（slice の試験では無い）。 */
    @org.springframework.beans.factory.annotation.Autowired
    private org.springframework.beans.factory.ObjectProvider<com.ses.service.security.PrivilegedSessionPolicy> privilegedSessionPolicy;
}

