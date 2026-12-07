package com.ses.test;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.module.paramnames.ParameterNamesModule;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.HttpMessageConverters;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.web.client.RestTemplate;

import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.List;
import java.util.TimeZone;

/**
 * 試験で使う、prod と同じ構成の HTTP の message converter（ENT-BOOT42-CI1）。
 *
 * <p>Spring Framework 7 の {@code new RestTemplate()} と standalone の MockMvc の既定の converter は、Jackson 3（{@code tools.jackson}。
 * Flyway 12 と Spring Boot 4 が classpath に入れる）があると JSON を Jackson 3 の converter だけで読み書きし、Jackson 2 の converter を
 * 入れない。Jackson 3 の converter は Jackson 2 の {@code JsonNode} を作れないので、freee の応答や PWA の payload を読む試験は
 * 落ち、他の型の試験は prod と違う Jackson 3 で通ってしまう。prod の RestTemplate（{@code AppConfig} の 5 つ）と Spring MVC は、
 * Spring Boot の {@code spring.http.converters.preferred-json-mapper: jackson2} で Jackson 2 の Boot の ObjectMapper を使う。</p>
 *
 * <p>ここでは Spring Boot の自動構成と同じ手順で作る: Spring の既定の converter に、UTF-8 の文字列の converter（Accept-Charset を
 * 書かない）と、{@code spring.jackson2.*} と Spring Boot の既定で作った Jackson 2 の ObjectMapper の JSON の converter を差す。
 * Spring MVC の側は、{@code WebConfig} と同じく文字列の converter の既定の文字コードを UTF-8 にする。prod の bean・Spring MVC と
 * 構成と ObjectMapper の設定が一致することは {@code com.ses.config.HttpClientJackson2ConverterTest} が確かめる。
 * app は {@code @JsonComponent}・{@code @JsonMixin} を持たないので、Boot がそのために足す空の module は入れない。</p>
 */
@SuppressWarnings({"deprecation", "removal"})
public final class ProductionHttpMessageConverters {

    private static final String DATE_FORMAT = "yyyy-MM-dd HH:mm:ss";
    private static final String TIME_ZONE = "Asia/Tokyo";

    private ProductionHttpMessageConverters() {
    }

    /**
     * application.yml の {@code spring.jackson2.*}（date-format・time-zone・write-dates-as-timestamps）と Spring Boot の既定
     * （日付と期間を timestamp で書かない・parameter names の module）で作る、Boot の bean と同じ設定の ObjectMapper。
     */
    public static ObjectMapper objectMapper() {
        TimeZone timeZone = TimeZone.getTimeZone(TIME_ZONE);
        SimpleDateFormat dateFormat = new SimpleDateFormat(DATE_FORMAT);
        dateFormat.setTimeZone(timeZone);
        return Jackson2ObjectMapperBuilder.json()
                .timeZone(timeZone)
                .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS,
                        SerializationFeature.WRITE_DURATIONS_AS_TIMESTAMPS)
                .dateFormat(dateFormat)
                .modulesToInstall(new ParameterNamesModule(JsonCreator.Mode.DEFAULT))
                .build();
    }

    /** prod の RestTemplate（Spring Boot の {@code RestTemplateBuilder} が作る物）と同じ並びの converter。 */
    public static List<HttpMessageConverter<?>> client() {
        List<HttpMessageConverter<?>> converters = new ArrayList<>();
        HttpMessageConverters.forClient()
                .registerDefaults()
                .withStringConverter(stringConverter())
                .withJsonConverter(new MappingJackson2HttpMessageConverter(objectMapper()))
                .build()
                .forEach(converters::add);
        return converters;
    }

    /** prod の RestTemplate と同じ converter を持つ RestTemplate。{@code MockRestServiceServer} を付けて使う。 */
    public static RestTemplate restTemplate() {
        return new RestTemplate(client());
    }

    /** prod の Spring MVC（Spring Boot の自動構成と {@code WebConfig}）と同じ並びの converter。standalone の MockMvc に渡す。 */
    public static HttpMessageConverter<?>[] server() {
        List<HttpMessageConverter<?>> converters = new ArrayList<>();
        HttpMessageConverters.forServer()
                .registerDefaults()
                .withStringConverter(stringConverter())
                .withJsonConverter(new MappingJackson2HttpMessageConverter(objectMapper()))
                .configureMessageConverters(converter -> {
                    if (converter instanceof StringHttpMessageConverter string) {
                        string.setDefaultCharset(StandardCharsets.UTF_8);
                    }
                })
                .build()
                .forEach(converters::add);
        return converters.toArray(HttpMessageConverter<?>[]::new);
    }

    /** Spring Boot の {@code spring.http.converters.string-encoding-charset}（既定 UTF-8）の文字列の converter。 */
    private static StringHttpMessageConverter stringConverter() {
        StringHttpMessageConverter converter = new StringHttpMessageConverter(StandardCharsets.UTF_8);
        converter.setWriteAcceptCharset(false);
        return converter;
    }
}
