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
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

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
    /** clamd の error の応答の終わり（例: {@code INSTREAM size limit exceeded. ERROR}）。 */
    private static final String ERROR_SUFFIX = " ERROR";

    private final UploadProperties properties;

    /**
     * 検査の結果を返す。検査できない時は、engine が使えない（接続の失敗・timeout・応答せずに切られた）ことと、その file だけが検査
     * できない（clamd の error の応答、file が読めない）ことを理由で分ける。clamd は大きさの超過を送信の途中で答えて接続を切る（切られた
     * 後では、届いた応答も失われることがある）ため、送りながら応答が届いていないかを見て、届いていればそこで止めて読む。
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
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(properties.getScannerHost(), properties.getScannerPort()),
                    properties.getScannerConnectTimeoutMs());
            socket.setSoTimeout(properties.getScannerReadTimeoutMs());
            DataOutputStream output = new DataOutputStream(socket.getOutputStream());
            BufferedInputStream input = new BufferedInputStream(socket.getInputStream());
            boolean sent = send(file, output, input);
            String response;
            try {
                response = readResponse(input);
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
            return FileScanResult.unavailable(response.isEmpty() ? FileScanResult.REASON_ENGINE_NO_RESPONSE
                    : FileScanResult.REASON_FILE_NOT_SCANNABLE);
        } catch (SocketException | SocketTimeoutException | UnknownHostException e) {
            return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_CONNECTION);
        } catch (RuntimeException e) {
            return FileScanResult.unavailable(FileScanResult.REASON_ENGINE_CONNECTION);
        }
    }

    /** file を送る。途中で応答が届いた・相手が切った等で送り切れなければ false（届いている応答を読む）。file を読めない時は例外。 */
    private static boolean send(InputStream file, DataOutputStream output, InputStream response) throws IOException {
        byte[] chunk = new byte[CHUNK_SIZE];
        try {
            output.write(INSTREAM_COMMAND);
        } catch (IOException e) {
            return false;
        }
        int read;
        while ((read = file.read(chunk)) >= 0) {
            if (read == 0) {
                continue;
            }
            try {
                if (response.available() > 0) {
                    return false;
                }
                output.writeInt(read);
                output.write(chunk, 0, read);
            } catch (IOException e) {
                return false;
            }
        }
        try {
            output.writeInt(0);
            output.flush();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private String readResponse(BufferedInputStream input) throws IOException {
        ByteArrayOutputStream response = new ByteArrayOutputStream();
        for (int i = 0; i < MAX_RESPONSE_BYTES; i++) {
            int value = input.read();
            if (value < 0 || value == 0 || value == '\n') {
                break;
            }
            response.write(value);
        }
        if (response.size() == MAX_RESPONSE_BYTES) {
            throw new IOException("scanner response is too long");
        }
        return response.toString(StandardCharsets.US_ASCII).trim();
    }
}
