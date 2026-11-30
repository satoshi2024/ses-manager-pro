package com.ses.service.security.impl;

import com.ses.common.enums.FileKind;
import com.ses.config.UploadProperties;
import com.ses.service.security.FileScanResult;
import com.ses.service.security.FileScanner;
import lombok.RequiredArgsConstructor;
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
@RequiredArgsConstructor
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

    private final UploadProperties properties;

    /**
     * 検査の結果を返す。検査できない時は、engine が使えない（接続の失敗・送受信の時間切れ・応答せずに切られた）ことと、その file だけが検査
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
            boolean sent = send(file, connection);
            String response;
            try {
                response = connection.readResponse();
            } catch (IOException e) {
                return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_CONNECTION);
            }
            if (!sent && !response.endsWith(ERROR_SUFFIX)) {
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

    /**
     * file を送る。途中で応答が届いた・相手が切った・時間切れなどで送り切れなければ false（届いている応答を読む）。file を読めない時だけ例外。
     */
    private static boolean send(InputStream file, Connection connection) throws IOException {
        byte[] chunk = new byte[CHUNK_SIZE];
        if (!connection.write(ByteBuffer.wrap(INSTREAM_COMMAND))) {
            return false;
        }
        int read;
        while ((read = file.read(chunk)) >= 0) {
            if (read == 0) {
                continue;
            }
            ByteBuffer packet = ByteBuffer.allocate(Integer.BYTES + read).putInt(read).put(chunk, 0, read).flip();
            if (!connection.write(packet)) {
                return false;
            }
        }
        return connection.write(ByteBuffer.allocate(Integer.BYTES).putInt(0).flip());
    }

    /**
     * clamd との接続。Socket の読取りの timeout は書込みには効かず、接続だけを受け付けて読まない clamd に対しては書込みで待ち続けるため、
     * 非同期の socket で、読み書きのどちらも、1 byte も進まない時間に上限（{@code scannerReadTimeoutMs}）を置く。
     */
    private static final class Connection implements AutoCloseable {

        private final SocketChannel channel;
        private final Selector selector;
        private final long timeoutMs;
        private SelectionKey key;

        private Connection(SocketChannel channel, Selector selector, long timeoutMs) {
            this.channel = channel;
            this.selector = selector;
            this.timeoutMs = Math.max(1L, timeoutMs);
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
                return connection;
            } catch (IOException | RuntimeException e) {
                connection.close();
                throw e;
            }
        }

        /** 全て書く。応答が届いた・相手が切った・時間切れの時は、書き切らずに false。 */
        boolean write(ByteBuffer data) {
            try {
                while (data.hasRemaining()) {
                    int ready = await(SelectionKey.OP_WRITE | SelectionKey.OP_READ);
                    if ((ready & SelectionKey.OP_READ) != 0) {
                        return false;
                    }
                    channel.write(data);
                }
                return true;
            } catch (IOException e) {
                return false;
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

        /** 操作のどれかができるまで待つ。上限の間に1つもできなければ例外。 */
        private int await(int operations) throws IOException {
            key.interestOps(operations);
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs);
            while (true) {
                long remaining = TimeUnit.NANOSECONDS.toMillis(deadline - System.nanoTime());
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
