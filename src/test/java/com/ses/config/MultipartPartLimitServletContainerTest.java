package com.ses.config;

import org.apache.catalina.connector.Connector;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.DispatcherServletAutoConfiguration;
import org.springframework.boot.servlet.autoconfigure.HttpEncodingAutoConfiguration;
import org.springframework.boot.servlet.autoconfigure.MultipartAutoConfiguration;
import org.springframework.boot.webmvc.autoconfigure.WebMvcAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.tomcat.TomcatWebServer;
import org.springframework.boot.tomcat.autoconfigure.servlet.TomcatServletWebServerAutoConfiguration;
import org.springframework.boot.web.server.servlet.context.ServletWebServerApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * multipart の part の header の上限と part の数の上限（{@code server.tomcat.max-part-header-size} 2KB・
 * {@code server.tomcat.max-part-count} 10）を、app の {@code application.yml} の値のまま確かめる（ENT-BOOT35 review P2-1、
 * ENT-BOOT35 delta review P3-1）。Spring Boot の既定の 512B（3.5・4.2 とも同じ）では、UTF-8 で長い日本語の file 名の upload が
 * 拒まれる。MockMvc は Tomcat の multipart の parser を通らないため、RANDOM_PORT の実 connector へ HTTP で送る。
 *
 * <ul>
 *   <li>connector に入った値: part の header の上限 2KB と part の数の上限 10 を読む。</li>
 *   <li>part の header の上限: header が 2KB に収まる request は届き、超える request は実 Tomcat の parser が止めて 413 になる。</li>
 *   <li>part の数の上限: 10 part の request は届き、11 part の request は実 Tomcat の parser が止めて 413 になる
 *       （Tomcat の {@code Request.parseParts} の上限は「{@code maxParameterCount} − query の引数の数」と {@code maxPartCount}
 *       の小さい方。{@code maxParameterCount} は既定の 1000 なので 10 で止まる）。</li>
 * </ul>
 *
 * <p>context は embedded Tomcat・DispatcherServlet・Spring MVC・multipart・文字コードの filter（app と同じ UTF-8 の強制）の
 * 自動構成と、試験用の controller だけを載せる。認証・CSRF・DB は載せない（上限は Tomcat の connector と parser の物で、
 * その前後の app の filter に関わらない）。値は {@code application.yml}（と test profile の {@code application-test.yml}。
 * どちらも試験の中では書き直さない）から読む。
 *
 * <p>loopback の socket を使うため、socket を開けない sandbox では動かない。
 *
 * <p>分離: RANDOM_PORT の HTTP の要求は試験の transaction を共有できず、この context は datasource も transaction manager も
 * 持たないため {@code @Transactional} は使わない（TestIsolationAuditTest の allowlist に登録。DB へは書かない）。
 * {@code @DirtiesContext} で class の終わりに context を閉じる。
 */
@SpringBootTest(classes = MultipartPartLimitServletContainerTest.MinimalMultipartWebApplication.class,
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class MultipartPartLimitServletContainerTest {

    private static final String UPLOAD = "/__multipart-part-limit";
    private static final String BOUNDARY = "----SesMultipartPartLimitBoundary7f3a";
    private static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
    /** Spring Boot の {@code server.tomcat.max-part-header-size} の既定（3.5・4.2 とも同じ。application.yml で上書きする前の値）。 */
    private static final int BOOT_DEFAULT_PART_HEADER_SIZE = 512;
    /** application.yml の {@code server.tomcat.max-part-header-size: 2KB}。 */
    private static final int APPLICATION_PART_HEADER_SIZE = 2048;
    /** file 名に使う日本語（UTF-8 で全て 1 字 3 byte）。 */
    private static final String JAPANESE = "案件の件名をそのまま付けた長い資料山田太郎スキルシート経歴書令和八年十二月版";

    @LocalServerPort
    private int port;

    @Autowired
    private ServletWebServerApplicationContext context;

    @Test
    void 実connectorはapplication_ymlのpartのheaderの上限2KBとpartの数の上限10を持つ() {
        Connector connector = ((TomcatWebServer) context.getWebServer()).getTomcat().getConnector();

        assertThat(connector.getMaxPartHeaderSize()).isEqualTo(APPLICATION_PART_HEADER_SIZE);
        assertThat(connector.getMaxPartCount()).isEqualTo(10);
    }

    @Test
    void 日本語200字のfile名のmultipartは拒まれずfile名と中身と項目がそのまま届く() throws Exception {
        String fileName = japanese(200) + ".xlsx";
        byte[] content = "PK\u0003\u0004 test".getBytes(StandardCharsets.ISO_8859_1);
        Multipart multipart = multipart(fileName, XLSX, content);
        assertThat(multipart.fileHeaderBytes())
                .as("前提: file の part の header は Boot の既定 512B を超え、application.yml の 2KB に収まる")
                .isGreaterThan(BOOT_DEFAULT_PART_HEADER_SIZE)
                .isLessThanOrEqualTo(APPLICATION_PART_HEADER_SIZE);
        int before = UploadEcho.CALLS.get();

        HttpResponse<String> response = post(multipart.body());

        assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
        assertThat(response.body())
                .isEqualTo(URLEncoder.encode(fileName, StandardCharsets.UTF_8) + "\n" + content.length + "\ncandidate-1");
        assertThat(UploadEcho.CALLS.get()).isEqualTo(before + 1);
    }

    @Test
    void partのheaderが2KBを超えるmultipartは413で拒まれcontrollerに届かない() throws Exception {
        String fileName = japanese(700) + ".pdf";
        Multipart multipart = multipart(fileName, MediaType.APPLICATION_PDF_VALUE, "%PDF-1.7 test".getBytes(StandardCharsets.US_ASCII));
        assertThat(multipart.fileHeaderBytes())
                .as("前提: file の part の header は application.yml の 2KB を超える")
                .isGreaterThan(APPLICATION_PART_HEADER_SIZE);
        int before = UploadEcho.CALLS.get();

        HttpResponse<String> response = post(multipart.body());

        // Tomcat の parser が SizeLimitExceededException で止め、Spring は MaxUploadSizeExceededException（413）に写す
        assertThat(response.statusCode()).as(response.body()).isEqualTo(413);
        assertThat(UploadEcho.CALLS.get()).isEqualTo(before);
    }

    @Test
    void partが10個のmultipartは届き11個のmultipartは413で拒まれcontrollerに届かない() throws Exception {
        byte[] content = "PK\u0003\u0004 test".getBytes(StandardCharsets.ISO_8859_1);
        int before = UploadEcho.CALLS.get();

        // file と candidateId に項目を 8 個足して 10 part（上限ちょうど）
        HttpResponse<String> accepted = post(multipart("parts.xlsx", XLSX, content, 8).body());

        assertThat(accepted.statusCode()).as(accepted.body()).isEqualTo(200);
        assertThat(accepted.body()).isEqualTo("parts.xlsx\n" + content.length + "\ncandidate-1");
        assertThat(UploadEcho.CALLS.get()).isEqualTo(before + 1);

        // 項目を 9 個足して 11 part。Tomcat の parser が FileCountLimitExceededException で止め、Spring は
        // MaxUploadSizeExceededException（413）に写す
        HttpResponse<String> rejected = post(multipart("parts.xlsx", XLSX, content, 9).body());

        assertThat(rejected.statusCode()).as(rejected.body()).isEqualTo(413);
        assertThat(UploadEcho.CALLS.get()).isEqualTo(before + 1);
    }

    private HttpResponse<String> post(byte[] body) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + UPLOAD))
                .timeout(Duration.ofSeconds(10))
                .header("Content-Type", "multipart/form-data; boundary=" + BOUNDARY)
                .POST(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(5)).build()
                .send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    /** {@link #JAPANESE} を繰り返して {@code length} 字にする。 */
    private static String japanese(int length) {
        StringBuilder name = new StringBuilder(length);
        while (name.length() < length) {
            name.append(JAPANESE.charAt(name.length() % JAPANESE.length()));
        }
        return name.toString();
    }

    /**
     * ブラウザの FormData と同じ形の multipart（file の part と項目 candidateId の part。file 名は UTF-8 の生の byte）。
     * {@code fileHeaderBytes} は Tomcat が上限と比べる file の part の header の byte 数（区切りの空行の CRLF まで含む）。
     */
    private static Multipart multipart(String fileName, String contentType, byte[] content) {
        return multipart(fileName, contentType, content, 0);
    }

    /** {@link #multipart(String, String, byte[])} の後ろに項目 {@code note1}〜{@code noteN} の part を {@code extraFields} 個足す。 */
    private static Multipart multipart(String fileName, String contentType, byte[] content, int extraFields) {
        String fileHeader = "Content-Disposition: form-data; name=\"file\"; filename=\"" + fileName + "\"\r\n"
                + "Content-Type: " + contentType + "\r\n\r\n";
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.writeBytes(("--" + BOUNDARY + "\r\n").getBytes(StandardCharsets.US_ASCII));
        byte[] fileHeaderBytes = fileHeader.getBytes(StandardCharsets.UTF_8);
        body.writeBytes(fileHeaderBytes);
        body.writeBytes(content);
        body.writeBytes(("\r\n--" + BOUNDARY + "\r\n"
                + "Content-Disposition: form-data; name=\"candidateId\"\r\n\r\n"
                + "candidate-1\r\n").getBytes(StandardCharsets.US_ASCII));
        for (int i = 1; i <= extraFields; i++) {
            body.writeBytes(("--" + BOUNDARY + "\r\n"
                    + "Content-Disposition: form-data; name=\"note" + i + "\"\r\n\r\n"
                    + "note-" + i + "\r\n").getBytes(StandardCharsets.US_ASCII));
        }
        body.writeBytes(("--" + BOUNDARY + "--\r\n").getBytes(StandardCharsets.US_ASCII));
        return new Multipart(body.toByteArray(), fileHeaderBytes.length);
    }

    private record Multipart(byte[] body, int fileHeaderBytes) {
    }

    @Configuration(proxyBeanMethods = false)
    @ImportAutoConfiguration({
            TomcatServletWebServerAutoConfiguration.class,
            DispatcherServletAutoConfiguration.class,
            WebMvcAutoConfiguration.class,
            MultipartAutoConfiguration.class,
            HttpEncodingAutoConfiguration.class})
    @Import(UploadEcho.class)
    static class MinimalMultipartWebApplication {
    }

    /** 受け取った file 名（URL encode して ASCII で返す）・大きさ・項目を返す試験用の controller。 */
    @RestController
    static class UploadEcho {

        static final AtomicInteger CALLS = new AtomicInteger();

        @PostMapping(path = UPLOAD, consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
        String upload(@RequestParam("file") MultipartFile file, @RequestParam("candidateId") String candidateId) {
            CALLS.incrementAndGet();
            return URLEncoder.encode(file.getOriginalFilename(), StandardCharsets.UTF_8) + "\n" + file.getSize() + "\n"
                    + candidateId;
        }
    }
}
