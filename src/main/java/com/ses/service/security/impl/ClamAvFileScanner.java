package com.ses.service.security.impl;

import com.ses.common.enums.FileKind;
import com.ses.config.UploadProperties;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.channels.SelectionKey;
import java.nio.channels.Selector;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** prodでClamAV daemonのINSTREAM protocolを利用するscanner adapter。 */
@Component
@Profile("prod")
@ConditionalOnProperty(prefix = "app.upload", name = "scanner-enabled", havingValue = "true", matchIfMissing = true)
public class ClamAvFileScanner implements FileScanner {

    private static final byte[] INSTREAM_COMMAND = "zINSTREAM\0".getBytes(StandardCharsets.US_ASCII);
    private static final int CHUNK_SIZE = 8192;
    private static final int MAX_RESPONSE_BYTES = 4096;
    private static final String VERSION = "clamav-instream";
    /** clamd の error の応答の終わり。 */
    private static final String ERROR_SUFFIX = " ERROR";
    /** 大きさの超過の応答（その file だけの失敗と分かる、ただ1つの error）。 */
    private static final String SIZE_LIMIT_RESPONSE = "INSTREAM size limit exceeded. ERROR";
    /** timeout の下限。0 は待ち続ける・1 秒未満は全ての検査が時間切れになる、設定の誤り。 */
    private static final int MIN_TIMEOUT_MS = 1000;
    /**
     * 1件の検査の全体の上限（読取りの timeout の倍数。接続の後から応答まで）。既定の 10 秒なら 30 秒で、再検査の1回の要求（20 秒を過ぎたら次の
     * file を始めない）と合わせても、ALB の idle timeout（60 秒）より短い。
     */
    private static final int TOTAL_TIMEOUT_FACTOR = 3;

    private final UploadProperties properties;

    /** 送信の結果。 */
    private enum Sending {
        /** 全て送った。 */
        DONE,
        /** 途中で応答が届いた・相手が切った（届いている応答を読む）。 */
        INTERRUPTED,
        /** 時間切れ（読まない相手から応答は来ないので、応答を待たない）。 */
        TIMED_OUT
    }

    /** 本番の起動で timeout の範囲を確かめる（範囲の外は起動しない。既定の値は範囲の内）。 */
    public ClamAvFileScanner(UploadProperties properties) {
        this.properties = properties;
        requireTimeout("FILE_SCANNER_CONNECT_TIMEOUT_MS", properties.getScannerConnectTimeoutMs());
        requireTimeout("FILE_SCANNER_READ_TIMEOUT_MS", properties.getScannerReadTimeoutMs());
    }

    private static void requireTimeout(String name, int value) {
        if (value < MIN_TIMEOUT_MS) {
            throw new IllegalStateException(name + " は " + MIN_TIMEOUT_MS + "（ミリ秒）以上で指定してください");
        }
    }

    /**
     * 検査の結果を返す。検査できない時は、engine が使えない（接続の失敗・送受信や全体の時間切れ・応答せずに切られた）ことと、その file だけが検査
     * できない（大きさの超過の応答、file が読めない）ことと、engine が error を答えた（一時 file を書けない・memory 不足など。その file の側か
     * engine の側かは決められない）ことを理由で分ける。clamd は大きさの超過を送信の途中で答えて接続を切る（切られた後では、届いた応答も
     * 失われることがある）ため、送りながら応答が届いていないかを見て、届いていればそこで止めて読む。
     */
    @Override
    public FileScanResult scan(Path quarantinedFile, FileKind kind) {
        try (InputStream file = Files.newInputStream(quarantinedFile)) {
            return scan(new BufferedInputStream(file));
        } catch (IOException | RuntimeException e) {
            return FileScanResult.unavailable(FileScanResult.REASON_FILE_UNREADABLE);
        }
    }

    private FileScanResult scan(InputStream file) throws IOException {
        Connection opened;
        try {
            opened = Connection.open(properties);
        } catch (IOException | RuntimeException e) {
            return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_CONNECTION);
        }
        try (Connection connection = opened) {
            Sending sending = send(file, connection);
            if (sending == Sending.TIMED_OUT) {
                return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_CONNECTION);
            }
            String response;
            try {
                response = connection.readResponse();
            } catch (IOException e) {
                return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_CONNECTION);
            }
            if (sending != Sending.DONE && !response.endsWith(ERROR_SUFFIX)) {
                // 送信に失敗した時の OK・FOUND は、file の一部だけの判定なので使わない。
                return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_CONNECTION);
            }
            if (response.endsWith(" OK")) {
                return FileScanResult.clean(VERSION);
            }
            if (response.endsWith(" FOUND")) {
                return FileScanResult.infected(VERSION);
            }
            if (response.isEmpty()) {
                return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_NO_RESPONSE);
            }
            return FileScanResult.unavailable(response.endsWith(SIZE_LIMIT_RESPONSE) ? FileScanResult.REASON_FILE_NOT_SCANNABLE
                    : FileScanResult.REASON_SCAN_ERROR);
        } catch (RuntimeException e) {
            return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_CONNECTION);
        }
    }

    /** file を送る。file を読めない時だけ例外。 */
    private static Sending send(InputStream file, Connection connection) throws IOException {
        byte[] chunk = new byte[CHUNK_SIZE];
        Sending sending = connection.write(ByteBuffer.wrap(INSTREAM_COMMAND));
        if (sending != Sending.DONE) {
            return sending;
        }
        int read;
        while ((read = file.read(chunk)) >= 0) {
            if (read == 0) {
                continue;
            }
            ByteBuffer packet = ByteBuffer.allocate(Integer.BYTES + read).putInt(read).put(chunk, 0, read).flip();
            sending = connection.write(packet);
            if (sending != Sending.DONE) {
                return sending;
            }
        }
        return connection.write(ByteBuffer.allocate(Integer.BYTES).putInt(0).flip());
    }

    /**
     * clamd との接続。Socket の読取りの timeout は書込みには効かず、接続だけを受け付けて読まない clamd に対しては書込みで待ち続けるため、
     * 非同期の socket で、読み書きのどちらも、1 byte も進まない時間に上限（{@code scannerReadTimeoutMs}）を置く。少しずつ進め続ける相手にも
     * 終わりがあるよう、全体にも上限（その {@value #TOTAL_TIMEOUT_FACTOR} 倍）を置く。
     */
    private static final class Connection implements AutoCloseable {

        private final SocketChannel channel;
        private final Selector selector;
        private final long timeoutNanos;
        private long totalDeadline;
        private SelectionKey key;

        private Connection(SocketChannel channel, Selector selector, long timeoutMs) {
            this.channel = channel;
            this.selector = selector;
            this.timeoutNanos = TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        }

        static Connection open(UploadProperties properties) throws IOException {
            Selector selector = Selector.open();
            SocketChannel channel;
            try {
                channel = SocketChannel.open();
            } catch (IOException e) {
                closeQuietly(selector);
                throw e;
            }
            Connection connection = new Connection(channel, selector, properties.getScannerReadTimeoutMs());
            try {
                channel.socket().connect(new InetSocketAddress(properties.getScannerHost(), properties.getScannerPort()),
                        properties.getScannerConnectTimeoutMs());
                channel.configureBlocking(false);
                connection.key = channel.register(selector, 0);
                connection.totalDeadline = System.nanoTime() + connection.timeoutNanos * TOTAL_TIMEOUT_FACTOR;
                return connection;
            } catch (IOException | RuntimeException e) {
                connection.close();
                throw e;
            }
        }

        /** 全て書く。応答が届いた・相手が切った・時間切れの時は、書き切らずに返す。 */
        Sending write(ByteBuffer data) {
            try {
                while (data.hasRemaining()) {
                    int ready = await(SelectionKey.OP_WRITE | SelectionKey.OP_READ);
                    if ((ready & SelectionKey.OP_READ) != 0) {
                        return Sending.INTERRUPTED;
                    }
                    channel.write(data);
                }
                return Sending.DONE;
            } catch (SocketTimeoutException e) {
                return Sending.TIMED_OUT;
            } catch (IOException e) {
                return Sending.INTERRUPTED;
            }
        }

        /** 応答の1行（区切りか切断まで）。時間切れは例外。 */
        String readResponse() throws IOException {
            ByteArrayOutputStream response = new ByteArrayOutputStream();
            ByteBuffer buffer = ByteBuffer.allocate(MAX_RESPONSE_BYTES);
            while (true) {
                await(SelectionKey.OP_READ);
                buffer.clear();
                if (channel.read(buffer) < 0) {
                    break;
                }
                buffer.flip();
                boolean end = false;
                while (!end && buffer.hasRemaining()) {
                    byte value = buffer.get();
                    end = value == 0 || value == '\n';
                    if (!end) {
                        response.write(value);
                    }
                }
                if (response.size() >= MAX_RESPONSE_BYTES) {
                    throw new IOException("scanner response is too long");
                }
                if (end) {
                    break;
                }
            }
            return response.toString(StandardCharsets.US_ASCII).trim();
        }

        /** 操作のどれかができるまで待つ。上限（進まない時間・全体）の間に1つもできなければ例外。 */
        private int await(int operations) throws IOException {
            key.interestOps(operations);
            long now = System.nanoTime();
            // 全体の上限が先に来る時は、それまでしか待たない（nanoTime は差で比べる）
            long budget = Math.min(timeoutNanos, totalDeadline - now);
            while (true) {
                long remaining = TimeUnit.NANOSECONDS.toMillis(budget - (System.nanoTime() - now));
                if (remaining <= 0 || Thread.currentThread().isInterrupted()) {
                    throw new SocketTimeoutException("scanner did not progress");
                }
                selector.select(remaining);
                // 選ばれた時だけ key の状態が書き換わる（選ばれなかった時は前の状態が残っているため、見ない）
                int ready = selector.selectedKeys().remove(key) ? key.readyOps() & operations : 0;
                if (ready != 0) {
                    return ready;
                }
            }
        }

        @Override
        public void close() {
            closeQuietly(selector);
            closeQuietly(channel);
        }

        private static void closeQuietly(Closeable closeable) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // 検査の結果は既に決まっている
            }
        }
    }
}
