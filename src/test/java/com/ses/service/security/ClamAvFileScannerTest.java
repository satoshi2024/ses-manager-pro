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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /** ENT-UI-C P3-5: 大きさの超過の、その file だけの応答は、engine の停止と分ける。 */
    @Test
    void 一つのfileだけの失敗の応答はengineの失敗と分ける() throws Exception {
        FileScanResult result = scanWithResponse("INSTREAM size limit exceeded. ERROR\0");
        assertEquals(FileScanResult.Status.UNAVAILABLE, result.status());
        assertEquals("scanner could not scan this file", result.reason());
    }

    /**
     * ENT-UI-D（ENT-UI-C review の P3-2）: 大きさの超過でない error（一時 file を書けない・memory 不足など）と、知らない応答は、その file の
     * 側の失敗と決められない。理由を分け、再検査の画面が続いた時に止められるようにする（1件では engine の停止とはしない）。
     */
    @Test
    void 大きさの超過でないerrorの応答はfileの側の失敗と分ける() throws Exception {
        for (String response : new String[]{"stream: Can't write to temporary file ERROR\0", "stream: Can't allocate memory ERROR\0",
                "stream: Heuristic limit ERROR\0", "UNKNOWN COMMAND\0"}) {
            FileScanResult result = scanWithResponse(response);
            assertEquals(FileScanResult.Status.UNAVAILABLE, result.status());
            assertEquals("scanner returned an error", result.reason(), response);
            org.junit.jupiter.api.Assertions.assertFalse(FileScanResult.isEngineReason(result.reason()), response);
        }
    }

    /**
     * ENT-UI-D（ENT-UI-C review の P3-1）: 接続だけを受け付けて読まない clamd に対して、書込みで待ち続けない（Socket の timeout は読込みに
     * しか効かない）。読取りの timeout と同じ長さの間、1 byte も進まなければ、engine の失敗として終わる。送信が時間切れなら応答は来ないので、
     * 応答をもう一度待たない（ENT-UI-D review の P3-2。待つと2倍の時間が掛かる）。
     */
    @Test
    void 読まない相手への送信は時間切れで終わり応答を待たずengineの失敗とする() throws Exception {
        Path file = tempDir.resolve("stalled.pdf");
        Files.write(file, new byte[32 * 1024 * 1024]);
        try (ServerSocket stalled = new ServerSocket(0)) {
            UploadProperties properties = properties(stalled.getLocalPort());
            properties.setScannerReadTimeoutMs(4000);
            CompletableFuture<FileScanResult> scan = CompletableFuture.supplyAsync(
                    () -> new ClamAvFileScanner(properties).scan(file, FileKind.SKILL_SHEET));
            try (Socket accepted = stalled.accept()) {
                long started = System.nanoTime();
                FileScanResult result = scan.get(20, TimeUnit.SECONDS);
                long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                assertEquals(FileScanResult.Status.UNAVAILABLE, result.status());
                assertEquals("scanner connection failed", result.reason());
                assertTrue(elapsed < 6500, "送信の時間切れの後に応答を待った: " + elapsed + "ms");
            }
        }
    }

    /**
     * ENT-UI-D review の P3-1: 少しずつ読み続ける相手でも、検査の全体の時間に上限（読取りの timeout の3倍）がある。要求の thread を占有し
     * 続けない。
     */
    @Test
    void 少しずつ読み続ける相手でも全体の上限で終わりengineの失敗とする() throws Exception {
        Path file = tempDir.resolve("trickle.pdf");
        Files.write(file, new byte[32 * 1024 * 1024]);
        try (ServerSocket trickle = new ServerSocket(0)) {
            CompletableFuture<Void> daemon = CompletableFuture.runAsync(() -> {
                try (Socket socket = trickle.accept()) {
                    while (socket.getInputStream().readNBytes(512 * 1024).length > 0) {
                        TimeUnit.MILLISECONDS.sleep(200);
                    }
                } catch (Exception closedByClient) {
                    // client が上限で切る
                }
            });
            UploadProperties properties = properties(trickle.getLocalPort());
            properties.setScannerReadTimeoutMs(1000);

            FileScanResult result = CompletableFuture.supplyAsync(
                    () -> new ClamAvFileScanner(properties).scan(file, FileKind.SKILL_SHEET)).get(9, TimeUnit.SECONDS);

            assertEquals(FileScanResult.Status.UNAVAILABLE, result.status());
            assertEquals("scanner connection failed", result.reason());
            daemon.get(20, TimeUnit.SECONDS);
        }
    }

    /**
     * ENT-UI-D review の P3-3: 1 秒未満（0 を含む）の timeout は、設定の誤りとして起動で拒む（受け付けると、全ての検査が時間切れになるか、
     * 待ち続ける）。既定の値（{@code UploadProperties} と {@code application.yml}）は受け付ける。
     */
    @Test
    void 一秒未満のtimeoutは起動で拒み既定の値は受け付ける() throws Exception {
        for (int invalid : new int[]{Integer.MIN_VALUE, -1, 0, 1, 999}) {
            UploadProperties read = properties(1);
            read.setScannerReadTimeoutMs(invalid);
            assertTrue(assertThrows(IllegalStateException.class, () -> new ClamAvFileScanner(read), "read " + invalid).getMessage()
                    .contains("FILE_SCANNER_READ_TIMEOUT_MS"));
            UploadProperties connect = properties(1);
            connect.setScannerConnectTimeoutMs(invalid);
            assertTrue(assertThrows(IllegalStateException.class, () -> new ClamAvFileScanner(connect), "connect " + invalid)
                    .getMessage().contains("FILE_SCANNER_CONNECT_TIMEOUT_MS"));
        }
        UploadProperties minimum = properties(1);
        minimum.setScannerReadTimeoutMs(1000);
        minimum.setScannerConnectTimeoutMs(1000);
        new ClamAvFileScanner(minimum);
        new ClamAvFileScanner(new UploadProperties());
        String yml = Files.readString(Path.of("src/main/resources/application.yml"), StandardCharsets.UTF_8);
        for (String name : new String[]{"CONNECT", "READ"}) {
            java.util.regex.Matcher value = java.util.regex.Pattern.compile("\\$\\{FILE_SCANNER_" + name
                    + "_TIMEOUT_MS:(\\d+)}").matcher(yml);
            assertTrue(value.find(), name);
            assertTrue(Integer.parseInt(value.group(1)) >= 1000, name);
        }
    }

    /**
     * 遅くても進んでいる間は切らない（送信の全体が timeout より長くても、途切れが timeout より短ければ最後まで送る）。止まる 1.5 秒・上限 5 秒・
     * 全体の上限 15 秒で、負荷の高い環境でも余裕がある。
     */
    @Test
    void 遅くても進んでいる送信は切らない() throws Exception {
        Path file = tempDir.resolve("slow.pdf");
        Files.write(file, new byte[32 * 1024 * 1024]);
        try (ServerSocket slow = new ServerSocket(0)) {
            CompletableFuture<Void> daemon = CompletableFuture.runAsync(() -> {
                try (Socket socket = slow.accept(); DataInputStream input = new DataInputStream(socket.getInputStream())) {
                    for (int i = 0; i < 4; i++) {
                        TimeUnit.MILLISECONDS.sleep(1500);
                        if (i == 0) {
                            input.readNBytes(10);
                        }
                        // 1 MiB ずつ読んで、また止まる
                        for (int read = 0; read < 1024 * 1024; ) {
                            int length = input.readInt();
                            input.readNBytes(length);
                            read += length;
                        }
                    }
                    int length;
                    while ((length = input.readInt()) > 0) {
                        input.readNBytes(length);
                    }
                    socket.getOutputStream().write("stream: OK\0".getBytes(StandardCharsets.US_ASCII));
                    socket.getOutputStream().flush();
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            UploadProperties properties = properties(slow.getLocalPort());
            properties.setScannerReadTimeoutMs(5000);

            FileScanResult result = new ClamAvFileScanner(properties).scan(file, FileKind.SKILL_SHEET);

            daemon.get(20, TimeUnit.SECONDS);
            assertEquals(FileScanResult.Status.CLEAN, result.status(), result.reason());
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

            daemon.get(15, TimeUnit.SECONDS);
            assertEquals(FileScanResult.Status.UNAVAILABLE, result.status());
            assertEquals("scanner could not scan this file", result.reason());
        }
    }

    @Test
    void 応答せずに切られた場合と時間切れと接続の失敗はengineの失敗とする() throws Exception {
        assertEquals("scanner did not respond", scanWithResponse("").reason());

        try (ServerSocket silent = new ServerSocket(0)) {
            Path file = Files.writeString(tempDir.resolve("silent.pdf"), "sample");
            UploadProperties properties = properties(silent.getLocalPort());
            properties.setScannerReadTimeoutMs(1000);
            assertEquals("scanner connection failed",
                    new ClamAvFileScanner(properties).scan(file, FileKind.SKILL_SHEET).reason(), "timeout");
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
            daemon.get(15, TimeUnit.SECONDS);
            return result;
        }
    }

    private UploadProperties properties(int port) {
        UploadProperties properties = new UploadProperties();
        properties.setScannerHost("127.0.0.1");
        properties.setScannerPort(port);
        // 応答がある試験は、負荷の高い環境でも時間切れにならない値にする（時間切れを確かめる試験は自分で短くする）
        properties.setScannerConnectTimeoutMs(5000);
        properties.setScannerReadTimeoutMs(5000);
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
