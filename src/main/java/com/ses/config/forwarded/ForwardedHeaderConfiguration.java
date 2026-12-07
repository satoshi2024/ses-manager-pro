package com.ses.config.forwarded;

import com.ses.common.util.ClientIpResolver;
import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.tomcat.autoconfigure.TomcatServerProperties;
import org.springframework.boot.web.server.autoconfigure.ConditionalOnForwardedHeaderStrategy;
import org.springframework.boot.web.server.autoconfigure.ForwardedHeaderStrategy;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.Ordered;
import org.springframework.web.filter.ForwardedHeaderFilter;

/**
 * {@code server.request.header.forwarded.strategy: framework}（Spring Boot 4.2 で {@code server.forward-headers-strategy}
 * から改名）のForwardedHeaderFilterを、清浄化付きの
 * {@link ForwardedHeaderSanitizingFilter} へ置き換える（FWD-SANITIZE）。
 *
 * <p>Boot標準の登録（Spring Boot 4 では {@code ServletWebServerConfiguration.ForwardedHeaderFilterConfiguration}）は
 * {@code @ConditionalOnMissingFilterBean(ForwardedHeaderFilter.class)} のため、ここで
 * {@code FilterRegistrationBean<ForwardedHeaderFilter>} を登録すると標準の無条件filterは登録されない。
 * order・dispatcher type・relative redirectはBoot標準と同じにし、清浄化以外の挙動を変えない。relative redirect は
 * {@code server.tomcat.servlet.use-relative-redirects}（Spring Boot 4.2 で {@code server.tomcat.use-relative-redirects} から移った。
 * 既定は false から true に変わったため application.yml で false を明示している）を読む。Spring Boot 4.2 の標準の filter は
 * {@code server.request.header.forwarded.*} で {@code Forwarded} と {@code X-Forwarded-*} のどちらを読むかと
 * {@code X-Forwarded-Prefix} を選べるが、この filter は {@link ForwardedHeaderFilter} の既定（両方を読み、prefix も読む。
 * Spring Framework 6 と同じ）のままにする。
 *
 * <p>登録の条件は Boot 標準の filter と同じ {@link ConditionalOnForwardedHeaderStrategy}（新名と旧名の両方を読み、
 * 両方あれば Boot が起動を止める）にし、どちらの名前で framework にしても標準 filter の代わりにこの filter が登録される。
 * strategyを {@code web-server}（旧 {@code native}）/{@code none} にした場合はこの設定も標準filterも登録されない。本番では
 * {@link ForwardedHeaderProductionValidator} がframework以外での起動を拒否する。
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnForwardedHeaderStrategy(ForwardedHeaderStrategy.FRAMEWORK)
public class ForwardedHeaderConfiguration {

    @Bean
    public FilterRegistrationBean<ForwardedHeaderFilter> sanitizingForwardedHeaderFilter(
            ClientIpResolver clientIpResolver, ObjectProvider<TomcatServerProperties> tomcatProperties) {
        ForwardedHeaderSanitizingFilter filter = new ForwardedHeaderSanitizingFilter(clientIpResolver);
        TomcatServerProperties properties = tomcatProperties.getIfAvailable();
        if (properties != null) {
            filter.setRelativeRedirects(properties.getServlet().isUseRelativeRedirects());
        }
        FilterRegistrationBean<ForwardedHeaderFilter> registration = new FilterRegistrationBean<>(filter);
        registration.setDispatcherTypes(DispatcherType.REQUEST, DispatcherType.ASYNC, DispatcherType.ERROR);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE);
        return registration;
    }
}
