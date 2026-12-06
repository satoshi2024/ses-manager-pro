package com.ses.migrator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;

/**
 * app が使う外の相手へ届くかの確認（{@code net preflight}）。<b>利用者名・password・token を1つも送らない</b>（DB は暗号化の開始までで login しない、
 * mail は認証も送信もしない、IdP は公開の文書だけを読む）。応答の本文は証拠に出さない。全ての待ちに上限がある。
 */
final class NetProbe {

    /** 相手の応答が期待と違う（message は決めた文だけで、応答の中身を含まない）。 */
    static final class Unexpected extends IOException {

        Unexpected(String message) {
            super(message);
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_BODY = 512 * 1024;
    private static final int MAX_LINE = 4_096;
    private static final int MYSQL_PROTOCOL = 10;
    private static final int CLIENT_SSL = 0x0800;
    /** CLIENT_PROTOCOL_41・CLIENT_SSL・CLIENT_SECURE_CONNECTION・CLIENT_PLUGIN_AUTH。 */
    private static final int CAPABILITIES = 0x0200 | CLIENT_SSL | 0x8000 | 0x80000;

    private final SSLContext tls;
    private final Duration timeout;

    NetProbe(SSLContext tls, Duration timeout) {
        this.tls = tls;
        this.timeout = timeout;
    }

    /**
     * MySQL: 通信の暗号化と、接続先の証明書（認証局と host 名）の検証まで。利用者名を送る前に切る。
     *
     * @return 観測（暗号化の版と server の版）
     */
    String mysql(String host, int port) throws IOException {
        try (Socket socket = connect(host, port)) {
            byte[] greeting = packet(socket.getInputStream());
            if (greeting.length == 0 || greeting[0] != MYSQL_PROTOCOL) {
                throw new Unexpected("MySQL の最初の応答ではありません（接続の元の address を拒まれているか、別の service です）");
            }
            int end = 1;
            while (end < greeting.length && greeting[end] != 0) {
                end++;
            }
            // 版の後: thread id 4、scramble 8、filler 1、capability の下位 2
            int capability = end + 1 + 4 + 8 + 1;
            if (capability + 1 >= greeting.length
                    || ((greeting[capability] & 0xff | (greeting[capability + 1] & 0xff) << 8) & CLIENT_SSL) == 0) {
                throw new Unexpected("DB が通信の暗号化に対応していません");
            }
            byte[] request = new byte[4 + 32];
            request[0] = 32;
            request[3] = 1;
            for (int index = 0; index < 4; index++) {
                request[4 + index] = (byte) (CAPABILITIES >>> 8 * index);
            }
            request[4 + 4 + 3] = 1;
            request[4 + 8] = 45;
            socket.getOutputStream().write(request);
            socket.getOutputStream().flush();
            String protocol = handshake(socket, host, port);
            String version = new String(greeting, 1, end - 1, StandardCharsets.US_ASCII).replaceAll("[^0-9A-Za-z._-]", "");
            return protocol + "、server " + version.substring(0, Math.min(version.length(), 40));
        }
    }

    /** ウイルスの検査の daemon。 */
    String clamd(String host, int port) throws IOException {
        try (Socket socket = connect(host, port)) {
            socket.getOutputStream().write("zPING\0".getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
            byte[] reply = socket.getInputStream().readNBytes(5);
            if (!Arrays.equals(reply, "PONG\0".getBytes(StandardCharsets.US_ASCII))) {
                throw new Unexpected("clamd の応答（PONG）ではありません");
            }
            return "PONG";
        }
    }

    /** mail の server: 通信の暗号化まで。login も送信もしない。 */
    String smtp(String host, int port, boolean implicit) throws IOException {
        try (Socket plain = connect(host, port)) {
            if (implicit) {
                try (SSLSocket secure = wrap(plain, host, port)) {
                    secure.startHandshake();
                    expect(secure.getInputStream(), "220");
                    quit(secure);
                    return secure.getSession().getProtocol() + "（接続の始めから暗号化）";
                }
            }
            InputStream in = plain.getInputStream();
            expect(in, "220");
            send(plain, "EHLO preflight.invalid");
            if (!expect(in, "250").toUpperCase(java.util.Locale.ROOT).contains("STARTTLS")) {
                throw new Unexpected("mail の server が STARTTLS に対応していません");
            }
            send(plain, "STARTTLS");
            expect(in, "220");
            try (SSLSocket secure = wrap(plain, host, port)) {
                secure.startHandshake();
                quit(secure);
                return secure.getSession().getProtocol() + "（STARTTLS）";
            }
        }
    }

    /** 外の HTTPS（応答の中身と status は問わない。届き、証明書を検証できれば合格）。 */
    String https(URI uri) throws IOException {
        HttpResponse<InputStream> response = get(uri);
        response.body().close();
        return "HTTP " + response.statusCode();
    }

    /** IdP の公開の設定（discovery）: 発行者が一致し、鍵の一覧を取れる。 */
    String oidc(URI issuer) throws IOException {
        String base = issuer.toString().replaceAll("/+$", "");
        JsonNode discovery = json(URI.create(base + "/.well-known/openid-configuration"), "IdP の設定（discovery）");
        if (!issuer.toString().equals(discovery.path("issuer").asText(null))) {
            throw new Unexpected("IdP の設定の発行者（issuer）が、--" + NetPreflight.OIDC + " の値とちょうど同じではありません（末尾の / の有無も含めて同じにします）");
        }
        for (String endpoint : new String[]{"authorization_endpoint", "token_endpoint", "jwks_uri", "userinfo_endpoint"}) {
            if (!discovery.path(endpoint).asText("").startsWith("https://")) {
                throw new Unexpected("IdP の設定に、https の " + endpoint + " がありません");
            }
        }
        JsonNode keys = json(uri(discovery.path("jwks_uri").asText()), "IdP の鍵の一覧（JWKS）").path("keys");
        if (!keys.isArray() || keys.isEmpty()) {
            throw new Unexpected("IdP の鍵の一覧（JWKS）が空です");
        }
        return "issuer が一致、署名の鍵 " + keys.size() + " 個";
    }

    /** file の保存先（EFS）に書けるか。access point の root に一時 file を作り、読み直して、消す（app が使う current の中には書かない）。 */
    static String efs(Path root) throws IOException {
        Path file = root.resolve(UploadsLayout.PREFLIGHT + UUID.randomUUID());
        byte[] content = UUID.randomUUID().toString().getBytes(StandardCharsets.US_ASCII);
        try {
            Files.write(file, content, StandardOpenOption.CREATE_NEW, StandardOpenOption.SYNC);
            if (!Arrays.equals(content, Files.readAllBytes(file))) {
                throw new Unexpected("書いた内容と読んだ内容が違います");
            }
        } finally {
            Files.deleteIfExists(file);
        }
        return "書く・読む・消すができた";
    }

    private JsonNode json(URI uri, String what) throws IOException {
        HttpResponse<InputStream> response = get(uri);
        try (InputStream body = response.body()) {
            if (response.statusCode() != 200) {
                throw new Unexpected(what + "を取れません（HTTP " + response.statusCode() + "）");
            }
            byte[] bytes = body.readNBytes(MAX_BODY + 1);
            if (bytes.length > MAX_BODY) {
                throw new Unexpected(what + "が大きすぎます");
            }
            return JSON.readTree(bytes);
        } catch (JsonProcessingException malformed) {
            throw new Unexpected(what + "が JSON ではありません");
        }
    }

    private HttpResponse<InputStream> get(URI uri) throws IOException {
        try {
            HttpClient client = HttpClient.newBuilder().sslContext(tls).connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER)
                    .version(HttpClient.Version.HTTP_1_1).build();
            HttpRequest request = HttpRequest.newBuilder(uri).timeout(timeout).header("Accept", "application/json")
                    .header("User-Agent", "ses-preflight").GET().build();
            return client.send(request, HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException late) {
            throw new Unexpected("応答が " + timeout.toSeconds() + " 秒で来ません");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new Unexpected("中断されました");
        }
    }

    /** 認証情報・query・fragment の無い https の URL だけ。 */
    static URI uri(String text) throws Unexpected {
        try {
            URI uri = URI.create(text);
            if ("https".equals(uri.getScheme()) && uri.getHost() != null && uri.getRawUserInfo() == null && uri.getRawQuery() == null
                    && uri.getRawFragment() == null) {
                return uri;
            }
        } catch (IllegalArgumentException malformed) {
            // 下で拒む
        }
        throw new Unexpected("https の URL ではありません（利用者名・query・fragment も使えません）");
    }

    private Socket connect(String host, int port) throws IOException {
        Socket socket = new Socket();
        try {
            socket.connect(new InetSocketAddress(host, port), (int) timeout.toMillis());
            socket.setSoTimeout((int) timeout.toMillis());
            return socket;
        } catch (IOException failure) {
            socket.close();
            throw failure;
        }
    }

    private String handshake(Socket socket, String host, int port) throws IOException {
        // 閉じる時に、終わりの知らせ（close_notify）だけを送る
        try (SSLSocket secure = wrap(socket, host, port)) {
            secure.startHandshake();
            return secure.getSession().getProtocol();
        }
    }

    /** 認証局と host 名の両方を検証する。 */
    private SSLSocket wrap(Socket socket, String host, int port) throws IOException {
        SSLSocket secure = (SSLSocket) tls.getSocketFactory().createSocket(socket, host, port, true);
        SSLParameters parameters = secure.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        parameters.setProtocols(new String[]{"TLSv1.3", "TLSv1.2"});
        secure.setSSLParameters(parameters);
        return secure;
    }

    private static byte[] packet(InputStream in) throws IOException {
        byte[] header = in.readNBytes(4);
        if (header.length < 4) {
            throw new EOFException();
        }
        int length = header[0] & 0xff | (header[1] & 0xff) << 8 | (header[2] & 0xff) << 16;
        if (length > MAX_LINE) {
            throw new Unexpected("MySQL の最初の応答ではありません（長すぎます）");
        }
        byte[] payload = in.readNBytes(length);
        if (payload.length < length) {
            throw new EOFException();
        }
        return payload;
    }

    /** 1行を、行の終わりの LF までちょうど読む（STARTTLS の後の暗号化の byte を先読みせず、LF も残さない）。 */
    private static String line(InputStream in) throws IOException {
        StringBuilder line = new StringBuilder();
        for (int value = in.read(); value != '\n'; value = in.read()) {
            if (value < 0) {
                throw new EOFException();
            }
            if (line.length() >= MAX_LINE) {
                throw new Unexpected("mail の server の応答が長すぎます");
            }
            if (value != '\r') {
                line.append((char) value);
            }
        }
        return line.toString();
    }

    private static String expect(InputStream in, String code) throws IOException {
        StringBuilder all = new StringBuilder();
        while (true) {
            String line = line(in);
            if (!line.startsWith(code) || all.length() > MAX_LINE * 4) {
                throw new Unexpected("mail の server の応答が期待（" + code + "）と違います");
            }
            all.append(line).append('\n');
            if (line.length() < 4 || line.charAt(3) != '-') {
                return all.toString();
            }
        }
    }

    private static void send(Socket socket, String line) throws IOException {
        OutputStream out = socket.getOutputStream();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        bytes.writeBytes((line + "\r\n").getBytes(StandardCharsets.US_ASCII));
        out.write(bytes.toByteArray());
        out.flush();
    }

    private static void quit(Socket socket) {
        try {
            send(socket, "QUIT");
        } catch (IOException ignored) {
            // 確認は終わっている
        }
    }
}
