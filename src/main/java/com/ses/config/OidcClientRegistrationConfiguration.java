package com.ses.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.InMemoryClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.util.StringUtils;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientAuthorizationCodeTokenResponseClient;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.web.client.RestClient;

/** OIDC有効時も起動時のremote discoveryへ依存しない固定metadata設定。 */
@Configuration
@EnableConfigurationProperties({OidcSecurityProperties.class, MfaSecurityProperties.class,
        PersistentSessionProperties.class, com.ses.service.accounting.AccountingTenantInventoryProperties.class})
public class OidcClientRegistrationConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "app.security.oidc", name = "enabled", havingValue = "true")
    ClientRegistrationRepository oidcClientRegistrationRepository(OidcSecurityProperties properties) {
        if (!StringUtils.hasText(properties.getIssuerUri())
                || !StringUtils.hasText(properties.getAuthorizationUri())
                || !StringUtils.hasText(properties.getTokenUri())
                || !StringUtils.hasText(properties.getJwkSetUri())
                || !StringUtils.hasText(properties.getUserInfoUri())
                || !StringUtils.hasText(properties.getClientId())
                || !StringUtils.hasText(properties.getClientSecret())) {
            throw new IllegalStateException("OIDC有効時はissuerと固定provider metadata、client credentialが必須です");
        }
        ClientRegistration registration = ClientRegistration.withRegistrationId(properties.getProviderRegistrationId())
                .clientId(properties.getClientId())
                .clientSecret(properties.getClientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
                .scope("openid", "profile", "email")
                .authorizationUri(properties.getAuthorizationUri())
                .tokenUri(properties.getTokenUri())
                .jwkSetUri(properties.getJwkSetUri())
                .userInfoUri(properties.getUserInfoUri())
                .userNameAttributeName("sub")
                .issuerUri(properties.getIssuerUri())
                .clientName("Enterprise OIDC")
                // PKCE（RFC 7636）を常に付ける: 認可の要求に S256 の code_challenge を、token の交換に code_verifier を送る。
                // client_secret_basic の confidential client でも、認可 code が横取り・差し込みされた時に交換を断てる。
                // RFC 9700（OAuth 2.0 Security BCP）は confidential client にも PKCE を勧め、RFC 7636 §5 は client が server の
                // 対応を問わず送るべき（SHOULD）としている。対応していない server は知らない parameter を無視する（RFC 6749 §3.1）
                // ため、IdP 側の設定は要らない。送る方式は S256 だけ（PKCE に対応する server が必ず実装する方式。plain は使わない）。
                // nonce による id token の結び付きはそのまま。Spring Security 7 の既定も true だが、IdP との取り決めの一部として
                // 明示する。設定では切り替えない（prod の必須の設定を増やさない）。code_verifier は認可の要求の属性として
                // state・nonce と一緒に HTTP session に残る（既定の HttpSessionOAuth2AuthorizationRequestRepository）。
                .clientSettings(ClientRegistration.ClientSettings.builder().requireProofKey(true).build())
                .build();
        return new InMemoryClientRegistrationRepository(registration);
    }

    @Bean
    @ConditionalOnProperty(prefix = "app.security.oidc", name = "enabled", havingValue = "true")
    OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> oidcTokenResponseClient(
            OidcSecurityProperties properties) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(Math.max(100, properties.getConnectTimeoutMillis()));
        requestFactory.setReadTimeout(Math.max(100, properties.getReadTimeoutMillis()));
        return tokenResponseClient(requestFactory);
    }

    /**
     * Spring Security 6.4 で RestTemplate の DefaultAuthorizationCodeTokenResponseClient は削除予定の非推奨になった。
     * RestClient の版へ移し、message converter と 4xx/5xx の扱い（OAuth2ErrorResponseErrorHandler）は既定と同じにして、
     * timeout を持つ request factory だけを差す。client 認証は client_secret_basic のまま（form に secret を載せない）で、form は
     * grant_type・認可 code・redirect_uri と、PKCE の code_verifier（認可の要求の属性から）を送る。
     * ただし Accept と Content-Type の header に charset=UTF-8 は付かなくなる（従来は {@code application/json;charset=UTF-8} と
     * {@code application/x-www-form-urlencoded;charset=UTF-8}、今は charset なし）。RFC 6749 の上では同じ意味で、form の値は
     * ASCII だけなので、従来の header を保つ converter は書かない。
     * 試験は request factory を差し替え、socket を開かずに送る内容と誤りの扱いを確かめる。
     */
    static OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> tokenResponseClient(
            ClientHttpRequestFactory requestFactory) {
        RestClient restClient = RestClient.builder()
                .requestFactory(requestFactory)
                .messageConverters(converters -> {
                    converters.clear();
                    converters.add(new FormHttpMessageConverter());
                    converters.add(new OAuth2AccessTokenResponseHttpMessageConverter());
                })
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler())
                .build();
        RestClientAuthorizationCodeTokenResponseClient client = new RestClientAuthorizationCodeTokenResponseClient();
        client.setRestClient(restClient);
        return client;
    }
}
