package com.ses.service.security;

import com.ses.common.enums.FileKind;
import com.ses.config.UploadProperties;
import com.ses.service.security.impl.ClamAvFileScanner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.DataInputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ClamAvFileScannerTest {

    @TempDir
    Path tempDir;

    @Test
    void clean応答を公開可能として返す() throws Exception {
        assertEquals(FileScanResult.Status.CLEAN, scanWithResponse("stream: OK\0").status());
    }

    @Test
    void found応答を感染として返す() throws Exception {
        assertEquals(FileScanResult.Status.INFECTED,
                scanWithResponse("stream: Win.Test.EICAR_HDB-1 FOUND\0").status());
    }

    @Test
    void scannerへ接続できない場合はunavailableを返す() throws Exception {
        int unusedPort;
        try (ServerSocket server = new ServerSocket(0)) {
            unusedPort = server.getLocalPort();
        }
        UploadProperties properties = properties(unusedPort);
        Path file = Files.writeString(tempDir.resolve("sample.pdf"), "sample");

        assertEquals(FileScanResult.Status.UNAVAILABLE,
                new ClamAvFileScanner(properties).scan(file, FileKind.SKILL_SHEET).status());
    }

    /** ENT-UI-C P3-5: 大きさの超過などの、その file だけの応答は、engine の停止と分ける。 */
    @Test
    void 一つのfileだけの失敗の応答はengineの失敗と分ける() throws Exception {
        for (String response : new String[]{"INSTREAM size limit exceeded. ERROR\0", "stream: Heuristic limit ERROR\0"}) {
            FileScanResult result = scanWithResponse(response);
            assertEquals(FileScanResult.Status.UNAVAILABLE, result.status());
            assertEquals("scanner could not scan this file", result.reason(), response);
        }
    }

    /** ENT-UI-C P3-5: clamd は大きさの超過を送信の途中で答えて切る。送信の失敗でも、届いた応答で file の側の失敗と分かる。 */
    @Test
    void 送信の途中で大きさの超過を答えて切られてもfileの側の失敗とする() throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<Void> daemon = CompletableFuture.runAsync(() -> {
                try (Socket socket = server.accept()) {
                    socket.getInputStream().readNBytes(64);
                    socket.getOutputStream().write("INSTREAM size limit exceeded. ERROR\0".getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                    socket.shutdownOutput();
                    socket.getInputStream().transferTo(java.io.OutputStream.nullOutputStream());
                } catch (java.net.SocketException closedByClient) {
                    // client は応答を読んだところで切る
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            Path file = tempDir.resolve("large.pdf");
            Files.write(file, new byte[32 * 1024 * 1024]);

            FileScanResult result = new ClamAvFileScanner(properties(server.getLocalPort())).scan(file, FileKind.SKILL_SHEET);

            daemon.get(5, TimeUnit.SECONDS);
            assertEquals(FileScanResult.Status.UNAVAILABLE, result.status());
            assertEquals("scanner could not scan this file", result.reason());
        }
    }

    @Test
    void 応答せずに切られた場合と時間切れと接続の失敗はengineの失敗とする() throws Exception {
        assertEquals("scanner did not respond", scanWithResponse("").reason());

        try (ServerSocket silent = new ServerSocket(0)) {
            Path file = Files.writeString(tempDir.resolve("silent.pdf"), "sample");
            assertEquals("scanner connection failed",
                    new ClamAvFileScanner(properties(silent.getLocalPort())).scan(file, FileKind.SKILL_SHEET).reason(), "timeout");
        }
        int unusedPort;
        try (ServerSocket server = new ServerSocket(0)) {
            unusedPort = server.getLocalPort();
        }
        Path file = Files.writeString(tempDir.resolve("refused.pdf"), "sample");
        assertEquals("scanner connection failed",
                new ClamAvFileScanner(properties(unusedPort)).scan(file, FileKind.SKILL_SHEET).reason(), "refused");
    }

    /** ENT-UI-C P3-5: 読めない file は、engine に接続せずに file の側の失敗とする。 */
    @Test
    void 読めないfileはfileの側の失敗とする() {
        assertEquals("file validation failed", new ClamAvFileScanner(properties(1)).scan(tempDir.resolve("missing.pdf"),
                FileKind.SKILL_SHEET).reason());
    }

    private FileScanResult scanWithResponse(String response) throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            CompletableFuture<Void> daemon = CompletableFuture.runAsync(() -> respond(server, response));
            Path file = Files.writeString(tempDir.resolve("sample-" + server.getLocalPort() + ".pdf"), "sample");
            FileScanResult result = new ClamAvFileScanner(properties(server.getLocalPort()))
                    .scan(file, FileKind.SKILL_SHEET);
            daemon.get(3, TimeUnit.SECONDS);
            return result;
        }
    }

    private UploadProperties properties(int port) {
        UploadProperties properties = new UploadProperties();
        properties.setScannerHost("127.0.0.1");
        properties.setScannerPort(port);
        properties.setScannerConnectTimeoutMs(1000);
        properties.setScannerReadTimeoutMs(1000);
        return properties;
    }

    private void respond(ServerSocket server, String response) {
        try (Socket socket = server.accept(); DataInputStream input = new DataInputStream(socket.getInputStream())) {
            input.readNBytes(10);
            int length;
            while ((length = input.readInt()) > 0) {
                input.readNBytes(length);
            }
            socket.getOutputStream().write(response.getBytes(StandardCharsets.US_ASCII));
            socket.getOutputStream().flush();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
