package com.ses.config;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.ses.dto.cloudsign.CloudSignAccessToken;
import com.ses.dto.cloudsign.CloudSignDocument;
import com.ses.test.ProductionHttpMessageConverters;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequestFactory;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import org.springframework.security.oauth2.client.endpoint.OAuth2AuthorizationCodeGrantRequest;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.endpoint.OAuth2AccessTokenResponse;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationExchange;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationRequest;
import org.springframework.security.oauth2.core.endpoint.OAuth2AuthorizationResponse;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * prod の外部 HTTP の client が JSON を Jackson 2 の型へ読めることと、試験の helper
 * （{@link ProductionHttpMessageConverters}）の converter が prod と同じ構成であることを、実の context の bean で確かめる（ENT-BOOT42-CI1）。
 *
 * <p>Spring Framework 7 の {@code new RestTemplate()} の既定の converter は、Jackson 3 が classpath にあると Jackson 3 の converter
 * だけを入れ、Jackson 2 の {@code JsonNode} を作れない。prod の 5 つの RestTemplate は {@code AppConfig} で Spring Boot の
 * {@code RestTemplateBuilder} から作るので、{@code spring.http.converters.preferred-json-mapper: jackson2} で Boot の Jackson 2 の
 * ObjectMapper の converter を持つ。ここではそれぞれの bean に {@link MockRestServiceServer} を付け、app が読む型（freee の
 * {@code JsonNode}・token の {@code Map}・CloudSign の DTO・文字列）を実際に読む。付けた後は bean の request factory を元に戻し、
 * 同じ context を使う他の試験へ替身を残さない。</p>
 *
 * <p>main で {@code AppConfig} の RestTemplate 以外の HTTP client が読むのは OIDC の 3 つの経路で、どれも Jackson 2 の型を使わない。</p>
 * <ul>
 *   <li>token の交換（{@code OidcClientRegistrationConfiguration#tokenResponseClient} の {@code RestClient}）: converter は Spring
 *       Security の {@link OAuth2AccessTokenResponseHttpMessageConverter} で、Spring Security 自身が選ぶ JSON の変換器（Jackson 3 が
 *       あれば Jackson 3）で応答を {@code Map<String, Object>} へ読む。最後の試験で、prod の {@code tokenResponseClient} を通して確かめる。</li>
 *   <li>user-info: {@code OidcLoginUserService} は {@code OidcUserService} に委ね、その {@code DefaultOAuth2UserService} は自前の
 *       {@code new RestTemplate()}（既定の converter、Jackson 3）で応答を {@code Map<String, Object>} へ読む。</li>
 *   <li>id_token の JWK: Spring Security の既定の {@code OidcIdTokenDecoderFactory} が JWK Set を文字列で取得し、Nimbus が解析する。</li>
 * </ul>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class HttpClientJackson2ConverterTest {

    /** {@code AppConfig} が定義する RestTemplate の bean の全て。 */
    private static final List<String> REST_TEMPLATES = List.of(
            "restTemplate", "webhookRestTemplate", "saasRestTemplate", "cloudsignRestTemplate", "aiRestTemplate");

    private static final String NODE_JSON = "{\"companies\":[{\"id\":9007199254740993,\"name\":\"山田 太郎\","
            + "\"role\":\"admin\"}],\"amount\":1234.50,\"flag\":true,\"nothing\":null}";

    @Autowired
    private ApplicationContext context;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RequestMappingHandlerAdapter handlerAdapter;

    record Sample(Long id, String name, String nullField, LocalDateTime createdAt, LocalDate workDate, Date legacyDate,
                  Instant instant, Duration duration, BigDecimal amount, Optional<String> maybe) {
    }

    record Incoming(LocalDateTime createdAt, Date legacyDate, LocalDate workDate) {
    }

    @Test
    void AppConfigの5つのRestTemplateはJSONをJackson2のJsonNodeとMapとappのDTOと文字列へ読む() {
        assertThat(context.getBeansOfType(RestTemplate.class).keySet()).as("main の RestTemplate の bean を全て確かめる")
                .containsExactlyInAnyOrderElementsOf(REST_TEMPLATES);

        for (String name : REST_TEMPLATES) {
            RestTemplate rest = context.getBean(name, RestTemplate.class);
            ClientHttpRequestFactory original = rawRequestFactory(rest);
            try {
                readAllTypes(name, rest);
            } finally {
                rest.setRequestFactory(original);
            }
            assertThat(rawRequestFactory(rest)).as("%s の request factory を元に戻した", name).isSameAs(original);
        }
    }

    @Test
    void 試験のhelperのconverterはprodのRestTemplateとSpringMVCと同じ並びでBootのObjectMapperを使う() {
        List<Class<?>> helperClient = classes(ProductionHttpMessageConverters.client());
        for (String name : REST_TEMPLATES) {
            List<HttpMessageConverter<?>> converters = context.getBean(name, RestTemplate.class).getMessageConverters();
            assertThat(classes(converters)).as(name).isEqualTo(helperClient);
            assertThat(jsonConverter(converters).getObjectMapper()).as(name).isSameAs(objectMapper);
            assertThat(stringConverter(converters).getDefaultCharset()).as(name).isEqualTo(StandardCharsets.UTF_8);
        }
        assertThat(stringConverter(ProductionHttpMessageConverters.client()).getDefaultCharset())
                .isEqualTo(StandardCharsets.UTF_8);

        List<HttpMessageConverter<?>> helperServer = Arrays.asList(ProductionHttpMessageConverters.server());
        assertThat(classes(helperServer)).as("standalone の MockMvc に渡す converter は Spring MVC と同じ並び")
                .isEqualTo(classes(handlerAdapter.getMessageConverters()));
        assertThat(jsonConverter(handlerAdapter.getMessageConverters()).getObjectMapper()).isSameAs(objectMapper);
        assertThat(stringConverters(helperServer)).extracting(StringHttpMessageConverter::getDefaultCharset)
                .containsOnly(StandardCharsets.UTF_8)
                .hasSameSizeAs(stringConverters(handlerAdapter.getMessageConverters()));
        assertThat(stringConverters(handlerAdapter.getMessageConverters()))
                .extracting(StringHttpMessageConverter::getDefaultCharset).containsOnly(StandardCharsets.UTF_8);
    }

    @Test
    void 試験のhelperのObjectMapperはBootのJackson2のObjectMapperと同じ設定で同じJSONを書き読む() throws Exception {
        ObjectMapper helper = ProductionHttpMessageConverters.objectMapper();

        assertThat(helper.getSerializationConfig().getSerializationFeatures())
                .isEqualTo(objectMapper.getSerializationConfig().getSerializationFeatures());
        assertThat(helper.getDeserializationConfig().getDeserializationFeatures())
                .isEqualTo(objectMapper.getDeserializationConfig().getDeserializationFeatures());
        for (MapperFeature feature : MapperFeature.values()) {
            assertThat(helper.isEnabled(feature)).as(feature.name()).isEqualTo(objectMapper.isEnabled(feature));
        }
        assertThat(helper.getSerializationConfig().getTimeZone().getID())
                .isEqualTo(objectMapper.getSerializationConfig().getTimeZone().getID()).isEqualTo("Asia/Tokyo");
        // spring.jackson2.parser.*・generator.*・locale・default-property-inclusion・property-naming-strategy が足されたら気付く
        assertThat(helper.getFactory().getParserFeatures()).as("parser")
                .isEqualTo(objectMapper.getFactory().getParserFeatures());
        assertThat(helper.getFactory().getGeneratorFeatures()).as("generator")
                .isEqualTo(objectMapper.getFactory().getGeneratorFeatures());
        assertThat(helper.getSerializationConfig().getLocale()).as("locale")
                .isEqualTo(objectMapper.getSerializationConfig().getLocale());
        assertThat(helper.getSerializationConfig().getDefaultPropertyInclusion()).as("inclusion")
                .isEqualTo(objectMapper.getSerializationConfig().getDefaultPropertyInclusion());
        assertThat(helper.getPropertyNamingStrategy()).as("naming")
                .isEqualTo(objectMapper.getPropertyNamingStrategy());
        // Boot が足す JsonComponentModule・JsonMixinModule（id が org.springframework.boot. で始まる）は helper に入れないので、
        // 中身が空であること（@JsonComponent・@JsonMixin が無いこと）を bean で確かめる。中身が入れば helper に足す必要がある。
        List<Module> bootModules = context.getBeansOfType(Module.class).values().stream()
                .filter(module -> module.getClass().getName().startsWith("org.springframework.boot."))
                .toList();
        assertThat(bootModules).extracting(module -> module.getClass().getSimpleName())
                .containsExactlyInAnyOrder("JsonComponentModule", "JsonMixinModule");
        for (Module module : bootModules) {
            assertThat(module).isInstanceOf(SimpleModule.class);
            for (String field : List.of("_serializers", "_deserializers", "_keySerializers", "_keyDeserializers",
                    "_abstractTypes", "_valueInstantiators", "_deserializerModifier", "_serializerModifier", "_mixins",
                    "_subtypes", "_namingStrategy")) {
                assertThat(ReflectionTestUtils.getField(module, field)).as(module.getClass().getSimpleName() + "." + field)
                        .isNull();
            }
        }
        assertThat(jacksonModules(helper)).isEqualTo(jacksonModules(objectMapper))
                // 登録の id（JavaTimeModule と ParameterNamesModule は module の名前、Jdk8Module は class の名前を id にする）
                .contains("jackson-datatype-jsr310",
                        "com.fasterxml.jackson.datatype.jdk8.Jdk8Module",
                        "jackson-module-parameter-names");

        Instant instant = Instant.parse("2026-12-07T01:15:30Z");
        Sample sample = new Sample(9007199254740993L, "山田 太郎", null, LocalDateTime.of(2026, 12, 7, 10, 15, 30),
                LocalDate.of(2026, 12, 7), Date.from(instant), instant, Duration.ofMinutes(90), new BigDecimal("1234.50"),
                Optional.empty());
        String written = objectMapper.writeValueAsString(sample);
        assertThat(helper.writeValueAsString(sample)).isEqualTo(written);
        assertThat(written).contains("\"workDate\":\"2026-12-07\"", "\"legacyDate\":\"2026-12-07 10:15:30\"",
                "\"createdAt\":\"2026-12-07T10:15:30\"");

        String incoming = "{\"createdAt\":\"2026-12-07T10:15:30\",\"legacyDate\":\"2026-12-07 10:15:30\","
                + "\"workDate\":\"2026-12-07\",\"unknown\":1}";
        assertThat(helper.readValue(incoming, Incoming.class)).isEqualTo(objectMapper.readValue(incoming, Incoming.class))
                .isEqualTo(new Incoming(LocalDateTime.of(2026, 12, 7, 10, 15, 30), Date.from(instant),
                        LocalDate.of(2026, 12, 7)));
    }

    @Test
    void OIDCのtokenの応答はSpringSecurityの変換器がMapへ読みJackson2の型を使わない() throws Exception {
        String json = "{\"access_token\":\"at-1\",\"token_type\":\"Bearer\",\"expires_in\":300,"
                + "\"scope\":\"openid profile\",\"id_token\":\"h.p.s\",\"extra\":{\"nested\":true}}";
        ClientHttpRequestFactory factory = (uri, httpMethod) -> {
            MockClientHttpRequest request = new MockClientHttpRequest(httpMethod, uri);
            MockClientHttpResponse reply = new MockClientHttpResponse(json.getBytes(StandardCharsets.UTF_8), HttpStatus.OK);
            reply.getHeaders().setContentType(MediaType.APPLICATION_JSON);
            request.setResponse(reply);
            return request;
        };

        // prod の token の交換の client（converter を Form と OAuth2AccessTokenResponseHttpMessageConverter に入れ替えた RestClient）を通す
        OAuth2AccessTokenResponse response = OidcClientRegistrationConfiguration.tokenResponseClient(factory)
                .getTokenResponse(oidcGrant());

        assertThat(response.getAccessToken().getTokenValue()).isEqualTo("at-1");
        assertThat(response.getAccessToken().getScopes()).containsExactlyInAnyOrder("openid", "profile");
        assertThat(Duration.between(response.getAccessToken().getIssuedAt(), response.getAccessToken().getExpiresAt()))
                .isEqualTo(Duration.ofSeconds(300));
        assertThat(response.getAdditionalParameters()).containsEntry("id_token", "h.p.s");
        assertThat(response.getAdditionalParameters().get("extra")).as("入れ子も Map で、Jackson の木の型ではない")
                .isInstanceOf(Map.class).isNotInstanceOf(JsonNode.class);
    }

    /** freee・CloudSign・token の交換が使う読み方を、1 つの bean で全て通す。 */
    private static void readAllTypes(String name, RestTemplate rest) {
        String base = "https://api.example.test/" + name;
        MockRestServiceServer server = MockRestServiceServer.bindTo(rest).build();
        server.expect(requestTo(base + "/node")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(NODE_JSON, MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "/token")).andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().string("grant_type=refresh_token&refresh_token=r-1"))
                .andRespond(withSuccess("{\"access_token\":\"a-2\",\"expires_in\":21600}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "/map")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"a-3\",\"expires_in\":3600}", MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "/document")).andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{\"id\":\"d1\",\"title\":\"契約書\",\"status\":1,\"unknown\":\"x\","
                        + "\"files\":[{\"id\":\"f1\",\"name\":\"a.pdf\",\"order\":0,\"total_pages\":2}],"
                        + "\"participants\":[{\"id\":\"p1\",\"email\":\"a@example.test\",\"order\":1,\"status\":0}]}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "/access-token")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"c-1\",\"expires_in\":3600,\"token_type\":\"Bearer\"}",
                        MediaType.APPLICATION_JSON));
        server.expect(requestTo(base + "/text")).andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"candidates\":[]}", MediaType.APPLICATION_JSON));

        JsonNode node = rest.exchange(base + "/node", HttpMethod.GET, new HttpEntity<>(new HttpHeaders()), JsonNode.class)
                .getBody();
        assertThat(node).as(name).isInstanceOf(ObjectNode.class);
        assertThat(node.path("companies").get(0).path("id").longValue()).as(name).isEqualTo(9007199254740993L);
        assertThat(node.path("companies").get(0).path("name").textValue()).as(name).isEqualTo("山田 太郎");
        assertThat(node.path("amount").decimalValue()).as(name).isEqualByComparingTo("1234.50");
        assertThat(node.path("flag").booleanValue()).as(name).isTrue();
        assertThat(node.get("nothing").isNull()).as(name).isTrue();

        HttpHeaders form = new HttpHeaders();
        form.setContentType(MediaType.APPLICATION_FORM_URLENCODED);
        MultiValueMap<String, String> body = new LinkedMultiValueMap<>();
        body.add("grant_type", "refresh_token");
        body.add("refresh_token", "r-1");
        JsonNode token = rest.postForObject(base + "/token", new HttpEntity<>(body, form), JsonNode.class);
        assertThat(token.path("access_token").textValue()).as(name).isEqualTo("a-2");
        assertThat(token.path("expires_in").asLong()).as(name).isEqualTo(21600L);

        Map<?, ?> map = rest.exchange(base + "/map", HttpMethod.POST, new HttpEntity<>(body, form), Map.class).getBody();
        assertThat(map.get("access_token")).as(name).isEqualTo("a-3");
        assertThat(map.get("expires_in")).as(name).isEqualTo(3600);

        CloudSignDocument document = rest.getForObject(base + "/document", CloudSignDocument.class);
        assertThat(document.id()).as(name).isEqualTo("d1");
        assertThat(document.status()).as(name).isEqualTo(1);
        assertThat(document.hasFileId("f1")).as(name).isTrue();
        assertThat(document.files().get(0).totalPages()).as(name).isEqualTo(2L);
        assertThat(document.hasParticipantId("p1")).as(name).isTrue();

        CloudSignAccessToken accessToken = rest.postForEntity(base + "/access-token", null, CloudSignAccessToken.class)
                .getBody();
        assertThat(accessToken).as(name).isEqualTo(new CloudSignAccessToken("c-1", 3600L, "Bearer"));

        assertThat(rest.postForObject(base + "/text", "{}", String.class)).as(name).isEqualTo("{\"candidates\":[]}");
        server.verify();
    }

    /** 認可 code の交換の要求（client 認証は prod と同じ client_secret_basic）。 */
    private static OAuth2AuthorizationCodeGrantRequest oidcGrant() {
        String redirectUri = "https://app.example.test/login/oauth2/code/enterprise";
        ClientRegistration registration = ClientRegistration.withRegistrationId("enterprise")
                .clientId("client-1")
                .clientSecret("secret-1")
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(redirectUri)
                .scope("openid", "profile")
                .authorizationUri("https://idp.example.test/authorize")
                .tokenUri("https://idp.example.test/token")
                .build();
        OAuth2AuthorizationRequest request = OAuth2AuthorizationRequest.authorizationCode()
                .authorizationUri(registration.getProviderDetails().getAuthorizationUri())
                .clientId(registration.getClientId())
                .redirectUri(redirectUri)
                .state("state-1")
                .build();
        OAuth2AuthorizationResponse response = OAuth2AuthorizationResponse.success("code-1")
                .redirectUri(redirectUri)
                .state("state-1")
                .build();
        return new OAuth2AuthorizationCodeGrantRequest(registration, new OAuth2AuthorizationExchange(request, response));
    }

    private static ClientHttpRequestFactory rawRequestFactory(RestTemplate rest) {
        return (ClientHttpRequestFactory) ReflectionTestUtils.getField(rest, "requestFactory");
    }

    private static List<Class<?>> classes(List<HttpMessageConverter<?>> converters) {
        return converters.stream().<Class<?>>map(Object::getClass).toList();
    }

    private static MappingJackson2HttpMessageConverter jsonConverter(List<HttpMessageConverter<?>> converters) {
        List<HttpMessageConverter<?>> json = converters.stream()
                .filter(converter -> converter.canRead(JsonNode.class, MediaType.APPLICATION_JSON)).toList();
        assertThat(json).as("JsonNode を読む converter は Jackson 2 の 1 つだけ").hasSize(1)
                .first().isInstanceOf(MappingJackson2HttpMessageConverter.class);
        return (MappingJackson2HttpMessageConverter) json.get(0);
    }

    private static StringHttpMessageConverter stringConverter(List<HttpMessageConverter<?>> converters) {
        List<StringHttpMessageConverter> strings = stringConverters(converters);
        assertThat(strings).hasSize(1);
        return strings.get(0);
    }

    private static List<StringHttpMessageConverter> stringConverters(List<HttpMessageConverter<?>> converters) {
        return converters.stream().filter(StringHttpMessageConverter.class::isInstance)
                .map(StringHttpMessageConverter.class::cast).toList();
    }

    private static Set<String> jacksonModules(ObjectMapper mapper) {
        return mapper.getRegisteredModuleIds().stream().map(String::valueOf)
                .filter(id -> !id.startsWith("org.springframework.boot."))
                .collect(Collectors.toSet());
    }
}
