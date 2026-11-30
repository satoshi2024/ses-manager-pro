package com.ses.migrator;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * 1行ずつ {@link SecretRedactor} を通して下の出力へ書く。行の途中の {@link #flush()} では書かない（秘密の値が2回の書込みに分かれて
 * 消し漏れるのを防ぐ）。残りは {@link #finish()} で書く。
 */
final class RedactingOutputStream extends OutputStream {

    private final OutputStream delegate;
    private final SecretRedactor redactor;
    private final ByteArrayOutputStream line = new ByteArrayOutputStream(256);

    RedactingOutputStream(OutputStream delegate, SecretRedactor redactor) {
        this.delegate = delegate;
        this.redactor = redactor;
    }

    @Override
    public synchronized void write(int value) throws IOException {
        line.write(value);
        if (value == '\n') {
            emit();
        }
    }

    @Override
    public synchronized void write(byte[] bytes, int offset, int length) throws IOException {
        for (int index = offset; index < offset + length; index++) {
            write(bytes[index]);
        }
    }

    @Override
    public synchronized void flush() throws IOException {
        delegate.flush();
    }

    /** 改行で終わらない残りを書く。 */
    synchronized void finish() throws IOException {
        if (line.size() > 0) {
            emit();
        }
        delegate.flush();
    }

    private void emit() throws IOException {
        String text = line.toString(StandardCharsets.UTF_8);
        line.reset();
        delegate.write(redactor.redact(text).getBytes(StandardCharsets.UTF_8));
        delegate.flush();
    }
}
