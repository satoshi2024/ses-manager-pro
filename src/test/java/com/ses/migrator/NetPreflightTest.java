package com.ses.migrator;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpsConfigurator;
import com.sun.net.httpserver.HttpsServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;
import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyFactory;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** {@code net preflight}: 相手を手元の server に替えて、届く・届かないの判断と、秘密を1つも送らないことを確かめる。 */
class NetPreflightTest {

    private static final Duration SHORT = Duration.ofMillis(1_500);

    @TempDir
    static Path tls;

    private static SSLContext serverTls;
    private static SSLContext trusted;
    private static MigratorTestTls certificates;

    private final List<AutoCloseable> closing = new ArrayList<>();
    private final List<String> received = Collections.synchronizedList(new ArrayList<>());
    private final List<String> output = new ArrayList<>();

    @BeforeAll
    static void 使い捨ての証明書を作る() throws Exception {
        certificates = MigratorTestTls.create(tls, "localhost");
        CertificateFactory factory = CertificateFactory.getInstance("X.509");
        Certificate certificate = factory.generateCertificate(new ByteArrayInputStream(certificates.serverCertificate()));
        Certificate authority = factory.generateCertificate(new ByteArrayInputStream(certificates.certificateAuthority()));
        String pem = new String(certificates.serverKey(), StandardCharsets.US_ASCII).replaceAll("-----[A-Z ]+-----|\\s", "");
        KeyStore keys = KeyStore.getInstance("PKCS12");
        keys.load(null, null);
        keys.setKeyEntry("server", KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(pem))), new char[0],
                new Certificate[]{certificate, authority});
        KeyManagerFactory managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, new char[0]);
        serverTls = SSLContext.getInstance("TLS");
        serverTls.init(managers.getKeyManagers(), null, null);
        KeyStore trust = KeyStore.getInstance("PKCS12");
        trust.load(null, null);
        trust.setCertificateEntry("ca", authority);
        TrustManagerFactory trustManagers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trustManagers.init(trust);
        trusted = SSLContext.getInstance("TLS");
        trusted.init(null, trustManagers.getTrustManagers(), null);
    }

    @AfterEach
    void 手元のserverを閉じる() throws Exception {
        for (AutoCloseable closeable : closing) {
            closeable.close();
        }
    }

    // ---- DB

    @Test
    void DBは暗号化の始めまでで切りloginの情報を送らない() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        ByteArrayOutputStream after = new ByteArrayOutputStream();
        int port = serve(socket -> {
            socket.getOutputStream().write(greeting(true));
            byte[] request = socket.getInputStream().readNBytes(36);
            received.add(java.util.HexFormat.of().formatHex(request));
            SSLSocket secure = server(socket);
            secure.startHandshake();
            after.writeBytes(secure.getInputStream().readAllBytes());
            done.countDown();
        });

        assertThat(probe().mysql("localhost", port)).startsWith("TLSv1.").endsWith("server 8.4.13-ses");

        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(received).singleElement().asString().as("SSLRequest（利用者名の手前まで）だけを送る").startsWith("20000001").hasSize(72);
        assertThat(after.size()).as("暗号化の後に何も送らない").isZero();
    }

    @Test
    void DBの証明書の認証局と名前の両方を検証する() throws Exception {
        int port = serve(socket -> {
            socket.getOutputStream().write(greeting(true));
            socket.getInputStream().readNBytes(36);
            server(socket).startHandshake();
        });
        assertThatThrownBy(() -> new NetProbe(SSLContext.getDefault(), SHORT).mysql("localhost", port)).as("信頼していない認証局")
                .isInstanceOf(javax.net.ssl.SSLException.class);
        int other = serve("127.0.0.2", socket -> {
            socket.getOutputStream().write(greeting(true));
            socket.getInputStream().readNBytes(36);
            server(socket).startHandshake();
        });
        assertThatThrownBy(() -> probe().mysql("127.0.0.2", other)).as("証明書の名前と違う相手").isInstanceOf(javax.net.ssl.SSLException.class);
    }

    @Test
    void DBでない相手と暗号化の無いDBと応答の無い相手を拒む() throws Exception {
        int plain = serve(socket -> socket.getOutputStream().write(greeting(false)));
        assertThatThrownBy(() -> probe().mysql("localhost", plain)).isInstanceOf(NetProbe.Unexpected.class).hasMessageContaining("暗号化に対応していません");
        int refused = serve(socket -> socket.getOutputStream().write(new byte[]{5, 0, 0, 0, (byte) 0xff, 1, 2, 3, 4}));
        assertThatThrownBy(() -> probe().mysql("localhost", refused)).isInstanceOf(NetProbe.Unexpected.class);
        int http = serve(socket -> socket.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".getBytes(StandardCharsets.US_ASCII)));
        assertThatThrownBy(() -> probe().mysql("localhost", http)).isInstanceOf(IOException.class);
        int silent = serve(socket -> socket.getInputStream().read());
        assertThatThrownBy(() -> probe().mysql("localhost", silent)).isInstanceOf(java.net.SocketTimeoutException.class);
        assertThatThrownBy(() -> probe().mysql("localhost", closedPort())).isInstanceOf(IOException.class);
    }

    // ---- mail

    @Test
    void mailはSTARTTLSまででloginも送信もしない() throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        int port = serve(socket -> {
            smtp(socket, "250-mail.example\r\n250-SIZE 100\r\n250 STARTTLS\r\n", true);
            done.countDown();
        });
        assertThat(probe().smtp("localhost", port, false)).contains("STARTTLS");
        assertThat(done.await(10, TimeUnit.SECONDS)).isTrue();
        assertThat(received).containsExactly("EHLO preflight.invalid", "STARTTLS", "QUIT");

        int implicit = serve(socket -> {
            SSLSocket secure = server(socket);
            secure.getOutputStream().write("220 mail.example\r\n".getBytes(StandardCharsets.US_ASCII));
            secure.getInputStream().read();
        });
        assertThat(probe().smtp("localhost", implicit, true)).contains("接続の始めから暗号化");
    }

    @Test
    void 暗号化の無いmailと信頼していない証明書のmailを拒む() throws Exception {
        int plain = serve(socket -> smtp(socket, "250-mail.example\r\n250 AUTH LOGIN\r\n", false));
        assertThatThrownBy(() -> probe().smtp("localhost", plain, false)).isInstanceOf(NetProbe.Unexpected.class).hasMessageContaining("STARTTLS");
        assertThat(received).as("暗号化が無ければ、その先へ進まない").containsExactly("EHLO preflight.invalid");
        int untrusted = serve(socket -> smtp(socket, "250 STARTTLS\r\n", true));
        assertThatThrownBy(() -> new NetProbe(SSLContext.getDefault(), SHORT).smtp("localhost", untrusted, false)).isInstanceOf(javax.net.ssl.SSLException.class);
        int wrong = serve(socket -> socket.getOutputStream().write("554 no SecretBanner\r\n".getBytes(StandardCharsets.US_ASCII)));
        assertThatThrownBy(() -> probe().smtp("localhost", wrong, false)).isInstanceOf(NetProbe.Unexpected.class).hasMessageNotContaining("SecretBanner");
    }

    // ---- ウイルスの検査

    @Test
    void clamdはPONGだけを合格にする() throws Exception {
        int port = serve(socket -> {
            received.add(new String(socket.getInputStream().readNBytes(6), StandardCharsets.US_ASCII));
            socket.getOutputStream().write("PONG\0".getBytes(StandardCharsets.US_ASCII));
        });
        assertThat(probe().clamd("localhost", port)).isEqualTo("PONG");
        assertThat(received).containsExactly("zPING\0");
        int wrong = serve(socket -> {
            socket.getInputStream().readNBytes(6);
            socket.getOutputStream().write("NOPE\0".getBytes(StandardCharsets.US_ASCII));
        });
        assertThatThrownBy(() -> probe().clamd("localhost", wrong)).isInstanceOf(NetProbe.Unexpected.class);
    }

    // ---- IdP・外の HTTPS

    @Test
    void IdPは発行者が一致し鍵があれば合格にする() throws Exception {
        String issuer = https(Map.of());
        assertThat(probe().oidc(URI.create(issuer))).contains("issuer が一致、署名の鍵 1 個");
        assertThat(received).containsExactly("GET /tenant/.well-known/openid-configuration", "GET /tenant/keys");
        assertThat(String.join("\n", received)).doesNotContain("Authorization").doesNotContain("Cookie");
    }

    @Test
    void IdPの発行者の違いと鍵の無い設定とhttpの宛先を拒む() throws Exception {
        for (Map<String, String> change : List.of(Map.of("issuer", "https://other.example/tenant"), Map.of("keys", "[]"),
                Map.of("keys", "\"x\""), Map.of("token_endpoint", "http://localhost/token"), Map.of("jwks_uri", ""), Map.of("status", "404"),
                Map.of("body", "<html>SecretBody</html>"), Map.of("jwks_uri", "https://user:pw@localhost/keys"))) {
            String issuer = https(change);
            assertThatThrownBy(() -> probe().oidc(URI.create(issuer))).as(change.toString()).isInstanceOf(NetProbe.Unexpected.class)
                    .hasMessageNotContaining("SecretBody").hasMessageNotContaining("other.example");
        }
        // 末尾の / だけの違いも、app では別の発行者になる
        String issuer = https(Map.of());
        assertThatThrownBy(() -> probe().oidc(URI.create(issuer + "/"))).isInstanceOf(NetProbe.Unexpected.class).hasMessageContaining("末尾の /");
    }

    @Test
    void 外のHTTPSは証明書を検証し転送先を辿らない() throws Exception {
        String base = https(Map.of("status", "302"));
        assertThat(probe().https(URI.create(base + "/redirect"))).isEqualTo("HTTP 302");
        assertThat(received).containsExactly("GET /tenant/redirect");
        assertThatThrownBy(() -> new NetProbe(SSLContext.getDefault(), SHORT).https(URI.create(base))).isInstanceOf(IOException.class);
    }

    @Test
    void 秘密を含み得るURLを受け付けない() {
        for (String url : List.of("http://idp.example/x", "https://user:pw@idp.example/x", "https://idp.example/x?token=1", "https://idp.example/x#y",
                "ftp://idp.example", "idp.example", "https:///x", "https://idp.example/a b")) {
            assertThatThrownBy(() -> NetProbe.uri(url)).as(url).isInstanceOf(NetProbe.Unexpected.class);
        }
    }

    // ---- file の保存先

    @Test
    void 保存先には一時fileを書いて消しcurrentの中には書かない(@TempDir Path root) throws Exception {
        Files.createDirectory(root.resolve("current"));
        assertThat(NetProbe.efs(root)).contains("消す");
        try (var files = Files.walk(root)) {
            assertThat(files.toList()).containsExactlyInAnyOrder(root, root.resolve("current"));
        }
        assertThatThrownBy(() -> NetProbe.efs(root.resolve("none"))).isInstanceOf(IOException.class);
    }

    // ---- 命令

    @Test
    void 引数の誤りは1つも接続せずに2で終わる() throws Exception {
        for (List<String> args : List.of(List.<String>of(), List.of("--oidc-issuer=http://idp.example"), List.of("--https=https://u:p@x.example"),
                List.of("--smtp=mail.example"), List.of("--smtp=mail.example:0"), List.of("--smtp=mail.example:70000"), List.of("--smtp-tls=starttls"),
                List.of("--smtp=mail.example:587", "--smtp-tls=none"), List.of("--clamd=a b:3310"), List.of("--uploads-root=uploads"),
                List.of("--expect-host=db.example"), List.of("--expect-schema=ses_manager_db"))) {
            Result result = run(Map.of(), args);
            assertThat(result.exit).as(args.toString()).isEqualTo(MigratorExit.USAGE);
        }
        assertThat(output).isEmpty();
    }

    @Test
    void 届く物と届かない物と確かめていない物を分けて書く(@TempDir Path root) throws Exception {
        int clamd = serve(socket -> {
            socket.getInputStream().readNBytes(6);
            socket.getOutputStream().write("PONG\0".getBytes(StandardCharsets.US_ASCII));
        });
        Result result = run(Map.of("HTTPS_PROXY", "http://user:SecretProxy@proxy.example:8080"), List.of("--clamd=localhost:" + clamd,
                "--uploads-root=" + root.toAbsolutePath()));
        assertThat(result.exit).as(result.message).isEqualTo(MigratorExit.SUCCESS);
        List<JsonNode> checks = MigratorProcess.checks(String.join("\n", output));
        assertThat(checks.stream().filter(check -> check.path("ok").asBoolean()).map(check -> check.path("title").asText()))
                .containsExactlyInAnyOrder("ウイルスの検査が応答する", "file の保存先に書き、読み、消せる");
        assertThat(checks.stream().filter(check -> check.path("observed").asText().startsWith("確かめていない"))).hasSize(4);
        assertThat(String.join("\n", output)).contains("HTTPS_PROXY").doesNotContain("SecretProxy").doesNotContain("proxy.example");

        output.clear();
        Result failed = run(Map.of(), List.of("--clamd=localhost:" + closedPort(), "--uploads-root=" + root.resolve("none").toAbsolutePath()));
        assertThat(failed.exit).isEqualTo(MigratorExit.VERIFICATION_FAILED);
        assertThat(MigratorProcess.checks(String.join("\n", output)).stream().filter(check -> check.path("ok").isBoolean() && !check.path("ok").asBoolean()))
                .hasSize(2).allSatisfy(check -> assertThat(check.path("fix").asText()).isNotBlank());
        assertThat(String.join("\n", output)).as("path を出さない").doesNotContain(root.getFileName().toString());
    }

    /** DB は、接続の設定（FLYWAY_URL）と同じ信頼の一覧で検証する。 */
    @Test
    void DBは接続の設定と同じ信頼の一覧で確かめる() throws Exception {
        int port = serve(socket -> {
            socket.getOutputStream().write(greeting(true));
            socket.getInputStream().readNBytes(36);
            SSLSocket secure = server(socket);
            secure.startHandshake();
            secure.getInputStream().read();
        });
        String url = "jdbc:mysql://localhost:" + port + "/ses_manager_db?sslMode=VERIFY_IDENTITY";
        List<String> args = List.of("--expect-host=localhost:" + port, "--expect-schema=ses_manager_db");
        JdbcTarget with = JdbcTarget.parse(url + certificates.trustParameters(), "localhost:" + port, "ses_manager_db");
        assertThat(with.port()).isEqualTo(port);
        assertThat(new NetProbe(NetPreflight.trust(with), SHORT).mysql("localhost", port)).startsWith("TLSv1.");
        Result trustedRun = run(Map.of(MigratorEnvironment.URL, url + certificates.trustParameters()), args);
        assertThat(trustedRun.exit).as(trustedRun.message + output).isEqualTo(MigratorExit.SUCCESS);
        assertThat(run(Map.of(MigratorEnvironment.URL, url), args).exit).as("既定の信頼の一覧には無い").isEqualTo(MigratorExit.VERIFICATION_FAILED);
        assertThat(String.join("\n", output)).contains("通信の暗号化か、証明書");
    }

    @Test
    void 終わらない確認は全体の上限で不合格にする() {
        assertThatThrownBy(() -> NetPreflight.limited(() -> {
            try {
                Thread.sleep(30_000);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            return "x";
        }, Duration.ofMillis(300))).isInstanceOf(NetProbe.Unexpected.class).hasMessageContaining("終わらない");
        assertThatThrownBy(() -> NetPreflight.limited(() -> {
            throw new IllegalStateException("x");
        }, SHORT)).isInstanceOf(IllegalStateException.class);
    }

    // ---- 部品

    private interface Handler {
        void handle(Socket socket) throws Exception;
    }

    private record Result(MigratorExit exit, String message) {
    }

    private Result run(Map<String, String> environment, List<String> args) {
        NetPreflight command = new NetPreflight(environment);
        try {
            List<String> words = new ArrayList<>(List.of("net", "preflight"));
            words.addAll(args);
            MigratorArguments arguments = MigratorArguments.parse(words.toArray(String[]::new));
            arguments.allowOnly(command.options());
            MigratorEvidence evidence = new MigratorEvidence(Clock.systemUTC(), new MigratorBuild(true, null, null, null), null, output::add);
            return new Result(MigratorExit.SUCCESS, command.execute(new MigratorContext(arguments, MigratorEnvironment.checked(environment,
                    command.environment()), evidence, new MigratorShutdown(), SecretRedactor.of(environment))));
        } catch (MigratorException failure) {
            return new Result(failure.exit(), failure.getMessage());
        }
    }

    private static NetProbe probe() {
        return new NetProbe(trusted, SHORT);
    }

    private int serve(Handler handler) throws IOException {
        return serve("127.0.0.1", handler);
    }

    private int serve(String address, Handler handler) throws IOException {
        ServerSocket server = new ServerSocket(0, 10, InetAddress.getByName(address));
        closing.add(server);
        Thread thread = new Thread(() -> {
            while (!server.isClosed()) {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(10_000);
                    handler.handle(socket);
                } catch (Exception closed) {
                    // 相手が切った・試験が終わった
                }
            }
        });
        thread.setDaemon(true);
        thread.start();
        return server.getLocalPort();
    }

    private static int closedPort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static SSLSocket server(Socket socket) throws IOException {
        SSLSocket secure = (SSLSocket) serverTls.getSocketFactory().createSocket(socket, null, socket.getPort(), false);
        secure.setUseClientMode(false);
        return secure;
    }

    /** MySQL の最初の応答（protocol 10）。 */
    private static byte[] greeting(boolean tls) {
        ByteArrayOutputStream payload = new ByteArrayOutputStream();
        payload.write(10);
        payload.writeBytes("8.4.13-ses\0".getBytes(StandardCharsets.US_ASCII));
        payload.writeBytes(new byte[4 + 8 + 1]);
        int capability = 0x0200 | 0x8000 | (tls ? 0x0800 : 0);
        payload.write(capability);
        payload.write(capability >>> 8);
        payload.writeBytes(new byte[40]);
        ByteArrayOutputStream packet = new ByteArrayOutputStream();
        packet.write(payload.size());
        packet.writeBytes(new byte[]{0, 0, 0});
        packet.writeBytes(payload.toByteArray());
        return packet.toByteArray();
    }

    private void smtp(Socket socket, String capabilities, boolean tls) throws Exception {
        InputStream in = socket.getInputStream();
        socket.getOutputStream().write("220 mail.example ESMTP\r\n".getBytes(StandardCharsets.US_ASCII));
        received.add(line(in));
        socket.getOutputStream().write(capabilities.getBytes(StandardCharsets.US_ASCII));
        if (!tls) {
            return;
        }
        received.add(line(in));
        socket.getOutputStream().write("220 go\r\n".getBytes(StandardCharsets.US_ASCII));
        SSLSocket secure = server(socket);
        secure.startHandshake();
        BufferedReader reader = new BufferedReader(new InputStreamReader(secure.getInputStream(), StandardCharsets.US_ASCII));
        for (String next = reader.readLine(); next != null; next = reader.readLine()) {
            received.add(next);
            if (next.equals("QUIT")) {
                return;
            }
        }
    }

    private static String line(InputStream in) throws IOException {
        StringBuilder text = new StringBuilder();
        for (int value = in.read(); value >= 0 && value != '\n'; value = in.read()) {
            if (value != '\r') {
                text.append((char) value);
            }
        }
        return text.toString();
    }

    /** 手元の IdP。{@code change} で応答の一部を替える。issuer の URL を返す。 */
    private String https(Map<String, String> change) throws IOException {
        received.clear();
        HttpsServer server = HttpsServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.setHttpsConfigurator(new HttpsConfigurator(serverTls));
        String base = "https://localhost:" + server.getAddress().getPort() + "/tenant";
        server.createContext("/", exchange -> {
            received.add(exchange.getRequestMethod() + " " + exchange.getRequestURI()
                    + (exchange.getRequestHeaders().containsKey("Authorization") ? " Authorization" : "")
                    + (exchange.getRequestHeaders().containsKey("Cookie") ? " Cookie" : ""));
            String body = exchange.getRequestURI().getPath().endsWith("/keys") ? "{\"keys\":" + change.getOrDefault("keys", "[{\"kty\":\"RSA\"}]") + "}"
                    : "{\"issuer\":\"" + change.getOrDefault("issuer", base) + "\",\"authorization_endpoint\":\"" + base + "/authorize\",\"token_endpoint\":\""
                    + change.getOrDefault("token_endpoint", base + "/token") + "\",\"jwks_uri\":\"" + change.getOrDefault("jwks_uri", base + "/keys")
                    + "\",\"userinfo_endpoint\":\"" + base + "/userinfo\"}";
            byte[] bytes = change.getOrDefault("body", body).getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Location", "https://localhost:1/never");
            exchange.sendResponseHeaders(Integer.parseInt(change.getOrDefault("status", "200")), bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
        closing.add(() -> server.stop(0));
        return base;
    }
}
