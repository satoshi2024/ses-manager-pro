package com.ses.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.oauth2.client.web.DefaultOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.endpoint.OAuth2AccessTokenResponseClient;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

class OidcClientRegistrationConfigurationTest {

    private static final String REDIRECT_URI = "https://ses.example/login/oauth2/code/enterprise";
    private static final String TOKEN_URI = "https://idp.example/token";
    /** client 認証の header で URL encode される文字（空白・「:」・「/」）を含む値。 */
    private static final String CLIENT_ID = "test client";
    private static final String CLIENT_SECRET = "s:e/cret";

    @Test
    void providerが到達不能でも固定metadataだけで起動用registrationを構築できる() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setEnabled(true);
        properties.setIssuerUri("http://127.0.0.1:1/unreachable");
        properties.setAuthorizationUri("http://127.0.0.1:1/authorize");
        properties.setTokenUri("http://127.0.0.1:1/token");
        properties.setJwkSetUri("http://127.0.0.1:1/jwks");
        properties.setUserInfoUri("http://127.0.0.1:1/userinfo");
        properties.setClientId("test-client");
        properties.setClientSecret("test-secret");
        OidcClientRegistrationConfiguration configuration = new OidcClientRegistrationConfiguration();

        ClientRegistrationRepository repository = assertTimeoutPreemptively(Duration.ofSeconds(1),
                () -> configuration.oidcClientRegistrationRepository(properties));
        ClientRegistration registration = repository.findByRegistrationId("enterprise");

        assertEquals("http://127.0.0.1:1/unreachable", registration.getProviderDetails().getIssuerUri());
        assertEquals("http://127.0.0.1:1/jwks", registration.getProviderDetails().getJwkSetUri());
    }

    /**
     * Spring Security 7 は authorization_code の client に PKCE を既定で付けるが、IdP との取り決めを Spring Boot 3.5 の時と
     * 同じに保つため付けない（認可の要求に code_challenge が無く、OIDC の nonce は付く）。
     */
    @Test
    void 認可の要求はSpringBoot3_5の時と同じくPKCEを付けずnonceを付ける() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setEnabled(true);
        properties.setIssuerUri("https://idp.example");
        properties.setAuthorizationUri("https://idp.example/authorize");
        properties.setTokenUri(TOKEN_URI);
        properties.setJwkSetUri("https://idp.example/jwks");
        properties.setUserInfoUri("https://idp.example/userinfo");
        properties.setClientId("test-client");
        properties.setClientSecret("test-secret");
        ClientRegistrationRepository repository = new OidcClientRegistrationConfiguration()
                .oidcClientRegistrationRepository(properties);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/oauth2/authorization/enterprise");
        request.setServletPath("/oauth2/authorization/enterprise");

        OAuth2AuthorizationRequest authorization = new DefaultOAuth2AuthorizationRequestResolver(repository,
                "/oauth2/authorization").resolve(request);

        assertThat(repository.findByRegistrationId("enterprise").getClientSettings().isRequireProofKey()).isFalse();
        assertThat(authorization.getAdditionalParameters()).containsKey("nonce")
                .doesNotContainKeys("code_challenge", "code_challenge_method");
        assertThat(authorization.getAttributes()).doesNotContainKey("code_verifier");
        assertThat(authorization.getAuthorizationRequestUri()).doesNotContain("code_challenge");
    }

    /**
     * token の交換は client_secret_basic（client ID と secret を URL encode した Basic の header）で送り、form に secret を載せない。
     * Spring Security 6.4 で非推奨になった RestTemplate の client から RestClient の client へ移しても、送る内容が変わらないことを確かめる。
     */
    @Test
    void tokenの交換はclient_secret_basicのheaderと認可codeのformを送り応答のtokenを返す() {
        AtomicReference<MockClientHttpRequest> sent = new AtomicReference<>();
        ClientHttpRequestFactory factory = respondWith(sent, HttpStatus.OK,
                "{\"access_token\":\"at-1\",\"token_type\":\"Bearer\",\"expires_in\":300,"
                        + "\"scope\":\"openid profile email\"}");

        OAuth2AccessTokenResponse response = OidcClientRegistrationConfiguration.tokenResponseClient(factory)
                .getTokenResponse(grant());

        assertThat(response.getAccessToken().getTokenValue()).isEqualTo("at-1");
        MockClientHttpRequest request = sent.get();
        assertThat(request.getMethod()).isEqualTo(HttpMethod.POST);
        assertThat(request.getURI().toString()).isEqualTo(TOKEN_URI);
        String basic = URLEncoder.encode(CLIENT_ID, StandardCharsets.UTF_8) + ":"
                + URLEncoder.encode(CLIENT_SECRET, StandardCharsets.UTF_8);
        assertThat(request.getHeaders().getFirst("Authorization"))
                .isEqualTo("Basic " + Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8)));
        assertThat(request.getHeaders().getContentType().isCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED)).isTrue();
        assertThat(request.getHeaders().getAccept())
                .anySatisfy(type -> assertThat(type.isCompatibleWith(MediaType.APPLICATION_JSON)).isTrue());
        assertThat(request.getBodyAsString(StandardCharsets.UTF_8))
                .contains("grant_type=authorization_code")
                .contains("code=code-1")
                .contains("redirect_uri=" + URLEncoder.encode(REDIRECT_URI, StandardCharsets.UTF_8))
                .doesNotContain("client_secret");
    }

    @Test
    void IdPのOAuth2の誤りの応答はその誤りのcodeのOAuth2AuthorizationExceptionになる() {
        ClientHttpRequestFactory factory = respondWith(new AtomicReference<>(), HttpStatus.BAD_REQUEST,
                "{\"error\":\"invalid_grant\",\"error_description\":\"code expired\"}");
        OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> client =
                OidcClientRegistrationConfiguration.tokenResponseClient(factory);

        assertThatThrownBy(() -> client.getTokenResponse(grant()))
                .isInstanceOfSatisfying(OAuth2AuthorizationException.class,
                        failure -> assertThat(failure.getError().getErrorCode()).isEqualTo("invalid_grant"));
    }

    /** 読取りの timeout（HttpURLConnection の SocketTimeoutException）は、従来どおり invalid_token_response の誤りで打ち切る。 */
    @Test
    void 読取りのtimeoutで打ち切られた交換はinvalid_token_responseのOAuth2AuthorizationExceptionになる() {
        ClientHttpRequestFactory factory = (uri, method) -> new MockClientHttpRequest(method, uri) {
            @Override
            protected ClientHttpResponse executeInternal() throws SocketTimeoutException {
                throw new SocketTimeoutException("Read timed out");
            }
        };
        OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> client =
                OidcClientRegistrationConfiguration.tokenResponseClient(factory);

        assertThatThrownBy(() -> client.getTokenResponse(grant()))
                .isInstanceOfSatisfying(OAuth2AuthorizationException.class,
                        failure -> assertThat(failure.getError().getErrorCode()).isEqualTo("invalid_token_response"));
    }

    /**
     * bean の oidcTokenResponseClient は、設定の connect/read の timeout を token の交換の接続に配線する。RestClient と request
     * factory は外から読めないため reflection で取り出し、接続の object を作るだけにする（HttpURLConnection は connect するまで
     * socket を開かない）。
     */
    @Test
    void beanのtokenの交換のclientは設定のconnectとreadのtimeoutを接続に配線する() throws IOException {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setConnectTimeoutMillis(1234);
        properties.setReadTimeoutMillis(5678);

        HttpURLConnection connection = tokenConnection(new OidcClientRegistrationConfiguration().oidcTokenResponseClient(properties));

        assertThat(connection.getConnectTimeout()).isEqualTo(1234);
        assertThat(connection.getReadTimeout()).isEqualTo(5678);
    }

    /** 100ms 未満（0 は無限の待ちになる）の設定は、従来どおり 100ms に上げる。 */
    @Test
    void beanのtokenの交換のclientは100ms未満のtimeoutを100msに上げる() throws IOException {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setConnectTimeoutMillis(0);
        properties.setReadTimeoutMillis(99);

        HttpURLConnection connection = tokenConnection(new OidcClientRegistrationConfiguration().oidcTokenResponseClient(properties));

        assertThat(connection.getConnectTimeout()).isEqualTo(100);
        assertThat(connection.getReadTimeout()).isEqualTo(100);
    }

    /** client の RestClient が使う request factory で token URI への接続の object を作る（connect はしない）。 */
    private static HttpURLConnection tokenConnection(
            OAuth2AccessTokenResponseClient<OAuth2AuthorizationCodeGrantRequest> client) throws IOException {
        Object restClient = ReflectionTestUtils.getField(client, "restClient");
        assertThat(restClient).as("client の RestClient").isInstanceOf(RestClient.class);
        Object factory = ReflectionTestUtils.getField(restClient, "clientRequestFactory");
        assertThat(factory).as("RestClient の request factory").isInstanceOf(SimpleClientHttpRequestFactory.class);
        ClientHttpRequest request = ((ClientHttpRequestFactory) factory).createRequest(URI.create(TOKEN_URI), HttpMethod.POST);
        Object connection = ReflectionTestUtils.getField(request, "connection");
        assertThat(connection).as("request の接続").isInstanceOf(HttpURLConnection.class);
        return (HttpURLConnection) connection;
    }

    /** 送った request を {@code sent} に残し、決めた status と JSON を返す request factory。socket は開かない。 */
    private static ClientHttpRequestFactory respondWith(AtomicReference<MockClientHttpRequest> sent,
                                                        HttpStatus status, String json) {
        return (uri, method) -> {
            MockClientHttpRequest request = new MockClientHttpRequest(method, uri);
            MockClientHttpResponse response = new MockClientHttpResponse(json.getBytes(StandardCharsets.UTF_8), status);
            response.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            request.setResponse(response);
            sent.set(request);
            return request;
        };
    }

    private static OAuth2AuthorizationCodeGrantRequest grant() {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setEnabled(true);
        properties.setIssuerUri("https://idp.example/issuer");
        properties.setAuthorizationUri("https://idp.example/authorize");
        properties.setTokenUri(TOKEN_URI);
        properties.setJwkSetUri("https://idp.example/jwks");
        properties.setUserInfoUri("https://idp.example/userinfo");
        properties.setClientId(CLIENT_ID);
        properties.setClientSecret(CLIENT_SECRET);
        ClientRegistration registration = new OidcClientRegistrationConfiguration()
                .oidcClientRegistrationRepository(properties).findByRegistrationId("enterprise");
        OAuth2AuthorizationRequest request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(registration.getProviderDetails().getAuthorizationUri())
                .clientId(registration.getClientId())
                .redirectUri(REDIRECT_URI)
                .state("state-1")
                .build();
        OAuth2AuthorizationResponse response = OAuth2AuthorizationResponse.success("code-1")
                .redirectUri(REDIRECT_URI)
                .state("state-1")
                .build();
        return new OAuth2AuthorizationCodeGrantRequest(registration, new OAuth2AuthorizationExchange(request, response));
    }
}
