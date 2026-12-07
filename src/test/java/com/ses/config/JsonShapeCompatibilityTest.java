package com.ses.config;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.i18n.I18nMessagesLoader;
import com.ses.common.result.ApiResult;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.restclient.RestTemplateBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.support.EncodedResource;
import org.springframework.core.io.support.PropertiesLoaderUtils;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.http.MockHttpOutputMessage;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.response.MockRestResponseCreators;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerAdapter;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Properties;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * API の JSON の形と {@code window.SES_MESSAGES} が Spring Boot 3.5 の時と同じであることを固定する（ENT-BOOT42）。
 *
 * <p>Spring Boot 4 の既定の JSON は Jackson 3 だが、この app は {@code spring-boot-jackson2} の互換で Jackson 2 のままにし、
 * {@code spring.http.converters.preferred-json-mapper: jackson2} で Spring MVC と {@code RestTemplateBuilder} の変換も
 * Jackson 2 にしている。どれかが外れると、日付の形式（{@code spring.jackson2.date-format}）・null の扱い・enum・
 * {@code ApiResult} の項目の順が黙って変わるので、ここで実際の変換器を通した文字列で確かめる。期待の文字列は
 * Spring Boot 3.5（Jackson 2.21・{@code spring.jackson.*} の同じ値）の出力と同じ。</p>
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class JsonShapeCompatibilityTest {

    @Autowired
    private RequestMappingHandlerAdapter handlerAdapter;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private RestTemplateBuilder restTemplateBuilder;

    @Autowired
    @Qualifier("cloudsignRestTemplate")
    private RestTemplate cloudsignRestTemplate;

    @Autowired
    private I18nMessagesLoader messagesLoader;

    enum Status { ACTIVE }

    record Sample(Long id, String name, String nullField, LocalDateTime createdAt, LocalDate workDate,
                  @JsonFormat(pattern = "HH:mm") LocalTime startTime, Date legacyDate, Instant instant,
                  OffsetDateTime offset, BigDecimal amount, Status status, Boolean flag, List<String> tags,
                  Optional<String> maybe, Optional<String> present) {
    }

    record Incoming(LocalDateTime createdAt, Date legacyDate, Status status) {
    }

    private static Sample sample() {
        Instant instant = Instant.parse("2026-12-07T01:15:30Z");
        return new Sample(9007199254740993L, "山田 太郎", null, LocalDateTime.of(2026, 12, 7, 10, 15, 30),
                LocalDate.of(2026, 12, 7), LocalTime.of(9, 30), Date.from(instant), instant,
                OffsetDateTime.of(2026, 12, 7, 10, 15, 30, 0, ZoneOffset.ofHours(9)), new BigDecimal("1234.50"),
                Status.ACTIVE, true, List.of("a", "b"), Optional.empty(), Optional.of("x"));
    }

    @Test
    void SpringMVCのJSONの変換はBootのJackson2のObjectMapperを使う() {
        HttpMessageConverter<?> json = handlerAdapter.getMessageConverters().stream()
                .filter(converter -> converter.canWrite(ApiResult.class, MediaType.APPLICATION_JSON))
                .findFirst().orElseThrow();

        assertThat(json).isInstanceOf(MappingJackson2HttpMessageConverter.class);
        assertThat(((MappingJackson2HttpMessageConverter) json).getObjectMapper()).isSameAs(objectMapper);
    }

    @Test
    void ApiResultの項目の順と日付と数とnullとenumとOptionalの形はBoot3_5と同じ() throws Exception {
        String body = writeWithMvcConverter(ApiResult.success(sample()));

        assertThat(body).isEqualTo("{\"code\":200,\"message\":\"処理が成功しました\",\"data\":{"
                + "\"id\":9007199254740993,\"name\":\"山田 太郎\",\"nullField\":null,"
                + "\"createdAt\":\"2026-12-07T10:15:30\",\"workDate\":\"2026-12-07\",\"startTime\":\"09:30\","
                + "\"legacyDate\":\"2026-12-07 10:15:30\",\"instant\":\"2026-12-07T01:15:30Z\","
                + "\"offset\":\"2026-12-07T10:15:30+09:00\",\"amount\":1234.50,\"status\":\"ACTIVE\",\"flag\":true,"
                + "\"tags\":[\"a\",\"b\"],\"maybe\":null,\"present\":\"x\"}}");
        assertThat(writeWithMvcConverter(ApiResult.error(500, "失敗")))
                .isEqualTo("{\"code\":500,\"message\":\"失敗\",\"data\":null}");
    }

    @Test
    void 受け取るJSONは知らない項目を無視し日付の形式とenumの名前を読む() throws Exception {
        MappingJackson2HttpMessageConverter json = mvcJsonConverter();

        Object read = json.read(Incoming.class, input(
                "{\"createdAt\":\"2026-12-07T10:15:30\",\"legacyDate\":\"2026-12-07 10:15:30\","
                        + "\"status\":\"ACTIVE\",\"unknown\":1}"));

        assertThat(read).isEqualTo(new Incoming(LocalDateTime.of(2026, 12, 7, 10, 15, 30),
                Date.from(Instant.parse("2026-12-07T01:15:30Z")), Status.ACTIVE));
    }

    @Test
    void RestTemplateBuilderの変換もBootのJackson2のObjectMapperでmultipartを書ける() {
        RestTemplate rest = restTemplateBuilder.build();
        HttpMessageConverter<?> json = rest.getMessageConverters().stream()
                .filter(converter -> converter.canRead(Map.class, MediaType.APPLICATION_JSON))
                .findFirst().orElseThrow();
        assertThat(json).isInstanceOf(MappingJackson2HttpMessageConverter.class);
        assertThat(((MappingJackson2HttpMessageConverter) json).getObjectMapper()).isSameAs(objectMapper);
        assertThat(cloudsignRestTemplate.getMessageConverters()).extracting(Object::getClass)
                .containsExactlyElementsOf(rest.getMessageConverters().stream().map(Object::getClass).toList());

        // CloudSign の upload と同じ形（file の Resource を含む MultiValueMap。Content-Type は変換器が決める）
        MockRestServiceServer server = MockRestServiceServer.bindTo(rest).build();
        byte[] pdf = "%PDF-1.7 test".getBytes(StandardCharsets.US_ASCII);
        server.expect(request -> {
            MockClientHttpRequest sent = (MockClientHttpRequest) request;
            assertThat(sent.getMethod()).isEqualTo(HttpMethod.POST);
            assertThat(sent.getHeaders().getContentType().isCompatibleWith(MediaType.MULTIPART_FORM_DATA)).isTrue();
            String text = sent.getBodyAsString(StandardCharsets.ISO_8859_1);
            assertThat(text).contains("name=\"uploadfile\"; filename=\"document-1.pdf\"").contains("%PDF-1.7 test")
                    .contains("name=\"name\"");
        }).andRespond(MockRestResponseCreators.withSuccess("{\"id\":\"d1\"}", MediaType.APPLICATION_JSON));
        MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<>();
        multipart.add("name", "document-1.pdf");
        multipart.add("uploadfile", new ByteArrayResource(pdf) {
            @Override
            public String getFilename() {
                return "document-1.pdf";
            }
        });

        Map<?, ?> response = rest.postForObject("https://cloudsign.example/documents/d1/files", multipart, Map.class);

        assertThat(response.get("id")).isEqualTo("d1");
        server.verify();
    }

    @Test
    void SES_MESSAGESは言語の辞書の全ての鍵と値をそのまま持ち日本語をescapeしない() throws Exception {
        for (Locale locale : List.of(Locale.JAPANESE, Locale.ENGLISH, Locale.SIMPLIFIED_CHINESE, Locale.KOREAN)) {
            String json = messagesLoader.getMessagesJson(locale);
            Map<String, String> actual = new TreeMap<>(new ObjectMapper().readValue(json, new TypeReference<Map<String, String>>() {
            }));

            assertThat(actual).as(locale.toString()).isEqualTo(expectedMessages(locale));
        }
        assertThat(messagesLoader.getMessagesJson(Locale.JAPANESE)).contains("\"app.title\":\"SES管理プロ\"");
    }

    /** I18nMessagesLoader と同じ規則（基底の辞書に、ja 以外は言語の辞書を重ねる）で、properties を直に読んだ期待値。 */
    private static Map<String, String> expectedMessages(Locale locale) throws Exception {
        Properties merged = new Properties();
        PropertiesLoaderUtils.fillProperties(merged,
                new EncodedResource(new ClassPathResource("messages.properties"), StandardCharsets.UTF_8));
        if (!Locale.JAPANESE.equals(locale)) {
            PropertiesLoaderUtils.fillProperties(merged,
                    new EncodedResource(new ClassPathResource("messages_" + locale + ".properties"), StandardCharsets.UTF_8));
        }
        Map<String, String> expected = new TreeMap<>();
        merged.stringPropertyNames().forEach(key -> expected.put(key, merged.getProperty(key)));
        assertThat(expected).as("辞書を読めている").hasSizeGreaterThan(1000);
        return expected;
    }

    private MappingJackson2HttpMessageConverter mvcJsonConverter() {
        return handlerAdapter.getMessageConverters().stream()
                .filter(MappingJackson2HttpMessageConverter.class::isInstance)
                .map(MappingJackson2HttpMessageConverter.class::cast)
                .findFirst().orElseThrow();
    }

    private String writeWithMvcConverter(Object value) throws Exception {
        MockHttpOutputMessage output = new MockHttpOutputMessage();
        mvcJsonConverter().write(value, MediaType.APPLICATION_JSON, output);
        return output.getBodyAsString(StandardCharsets.UTF_8);
    }

    private static MockHttpInputMessage input(String json) {
        MockHttpInputMessage input = new MockHttpInputMessage(json.getBytes(StandardCharsets.UTF_8));
        input.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        return input;
    }
}
