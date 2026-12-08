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
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.net.HttpURLConnection;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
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
     * 認可の要求は PKCE（RFC 7636）の S256 の code_challenge と OIDC の nonce を付ける。code_verifier は認可の要求の属性（HTTP session に
     * 保存される側）にだけ残し、IdP へ送る URI には載せない。
     */
    @Test
    void 認可の要求はPKCEのS256のcode_challengeとnonceを付けcode_verifierは属性だけに残す() {
        ClientRegistrationRepository repository = new OidcClientRegistrationConfiguration()
                .oidcClientRegistrationRepository(enterpriseProperties("test-client", "test-secret"));

        OAuth2AuthorizationRequest authorization = resolveAuthorization(repository);

        assertThat(repository.findByRegistrationId("enterprise").getClientSettings().isRequireProofKey()).isTrue();
        String verifier = authorization.getAttribute(PkceParameterNames.CODE_VERIFIER);
        assertThat(verifier).as("code_verifier（RFC 7636 §4.1 の文字と長さ）").matches("[A-Za-z0-9._~-]{43,128}");
        assertThat(authorization.getAdditionalParameters())
                .containsEntry(PkceParameterNames.CODE_CHALLENGE, s256(verifier))
                .containsEntry(PkceParameterNames.CODE_CHALLENGE_METHOD, "S256")
                .containsKey(OidcParameterNames.NONCE)
                .doesNotContainKey(PkceParameterNames.CODE_VERIFIER);
        assertThat(authorization.getAttributes()).containsKey(OidcParameterNames.NONCE);
        assertThat(authorization.getAuthorizationRequestUri())
                .contains("code_challenge=" + s256(verifier))
                .contains("code_challenge_method=S256")
                .contains("nonce=")
                .doesNotContain(PkceParameterNames.CODE_VERIFIER)
                .doesNotContain(verifier);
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

    /**
     * token の交換は、認可の要求の属性に残した code_verifier を form に載せる（RFC 7636 §4.5）。client 認証は client_secret_basic のまま
     * （Basic の header）で、form に client_secret も client_id も載せない。認可の要求は実際の registration と resolver で作る。
     */
    @Test
    void tokenの交換は認可の要求のcode_verifierをformに載せclient認証はclient_secret_basicのまま() {
        AtomicReference<MockClientHttpRequest> sent = new AtomicReference<>();
        ClientHttpRequestFactory factory = respondWith(sent, HttpStatus.OK,
                "{\"access_token\":\"at-1\",\"token_type\":\"Bearer\",\"expires_in\":300,"
                        + "\"scope\":\"openid profile email\"}");
        ClientRegistrationRepository repository = new OidcClientRegistrationConfiguration()
                .oidcClientRegistrationRepository(enterpriseProperties(CLIENT_ID, CLIENT_SECRET));
        OAuth2AuthorizationRequest authorization = resolveAuthorization(repository);

        OidcClientRegistrationConfiguration.tokenResponseClient(factory)
                .getTokenResponse(grant(repository.findByRegistrationId("enterprise"), authorization));

        MockClientHttpRequest request = sent.get();
        String basic = URLEncoder.encode(CLIENT_ID, StandardCharsets.UTF_8) + ":"
                + URLEncoder.encode(CLIENT_SECRET, StandardCharsets.UTF_8);
        assertThat(request.getHeaders().getFirst("Authorization"))
                .isEqualTo("Basic " + Base64.getEncoder().encodeToString(basic.getBytes(StandardCharsets.UTF_8)));
        String verifier = authorization.getAttribute(PkceParameterNames.CODE_VERIFIER);
        assertThat(verifier).as("認可の要求の属性の code_verifier").isNotBlank();
        MultiValueMap<String, String> form = formParameters(request.getBodyAsString(StandardCharsets.UTF_8));
        assertThat(form.get(PkceParameterNames.CODE_VERIFIER)).containsExactly(verifier);
        assertThat(form.toSingleValueMap())
                .containsEntry("grant_type", "authorization_code")
                .containsEntry("code", "code-1")
                .containsEntry("redirect_uri", REDIRECT_URI)
                .doesNotContainKeys("client_secret", "client_id", PkceParameterNames.CODE_CHALLENGE,
                        PkceParameterNames.CODE_CHALLENGE_METHOD, OidcParameterNames.NONCE);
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
        ClientRegistration registration = new OidcClientRegistrationConfiguration()
                .oidcClientRegistrationRepository(enterpriseProperties(CLIENT_ID, CLIENT_SECRET))
                .findByRegistrationId("enterprise");
        OAuth2AuthorizationRequest request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(registration.getProviderDetails().getAuthorizationUri())
                .clientId(registration.getClientId())
                .redirectUri(REDIRECT_URI)
                .state("state-1")
                .build();
        return grant(registration, request);
    }

    /** 認可の要求に対し、IdP が認可 code「code-1」を返した後の交換の要求。 */
    private static OAuth2AuthorizationCodeGrantRequest grant(ClientRegistration registration,
                                                             OAuth2AuthorizationRequest authorization) {
        OAuth2AuthorizationResponse response = OAuth2AuthorizationResponse.success("code-1")
                .redirectUri(authorization.getRedirectUri())
                .state(authorization.getState())
                .build();
        return new OAuth2AuthorizationCodeGrantRequest(registration, new OAuth2AuthorizationExchange(authorization, response));
    }

    private static OidcSecurityProperties enterpriseProperties(String clientId, String clientSecret) {
        OidcSecurityProperties properties = new OidcSecurityProperties();
        properties.setEnabled(true);
        properties.setIssuerUri("https://idp.example/issuer");
        properties.setAuthorizationUri("https://idp.example/authorize");
        properties.setTokenUri(TOKEN_URI);
        properties.setJwkSetUri("https://idp.example/jwks");
        properties.setUserInfoUri("https://idp.example/userinfo");
        properties.setClientId(clientId);
        properties.setClientSecret(clientSecret);
        return properties;
    }

    /**
     * login の画面の入口（{@code /oauth2/authorization/enterprise}）への要求から、oauth2Login の既定の resolver が作る認可の要求。
     * redirect URI の {@code {baseUrl}} は {@link #REDIRECT_URI} の origin になる。
     */
    private static OAuth2AuthorizationRequest resolveAuthorization(ClientRegistrationRepository repository) {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/oauth2/authorization/enterprise");
        request.setServletPath("/oauth2/authorization/enterprise");
        request.setScheme("https");
        request.setServerName("ses.example");
        request.setServerPort(443);
        request.setSecure(true);
        OAuth2AuthorizationRequest authorization = new DefaultOAuth2AuthorizationRequestResolver(repository,
                "/oauth2/authorization").resolve(request);
        assertThat(authorization).as("認可の要求").isNotNull();
        assertThat(authorization.getRedirectUri()).isEqualTo(REDIRECT_URI);
        return authorization;
    }

    /** RFC 7636 §4.2 の S256: BASE64URL(SHA-256(ASCII(code_verifier)))（padding なし）。 */
    static String s256(String verifier) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII));
            return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** application/x-www-form-urlencoded の body を名前ごとの値に戻す。 */
    static MultiValueMap<String, String> formParameters(String body) {
        MultiValueMap<String, String> parameters = new LinkedMultiValueMap<>();
        for (String pair : body.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int separator = pair.indexOf('=');
            String name = separator < 0 ? pair : pair.substring(0, separator);
            String value = separator < 0 ? "" : pair.substring(separator + 1);
            parameters.add(URLDecoder.decode(name, StandardCharsets.UTF_8), URLDecoder.decode(value, StandardCharsets.UTF_8));
        }
        return parameters;
    }
}
