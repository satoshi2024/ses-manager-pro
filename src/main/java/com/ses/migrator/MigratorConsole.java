package com.ses.migrator;

import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;

/**
 * migrator の出力。log・利用の説明・証拠の1行を、全て {@link RedactingOutputStream} を通した1つの stdout へ書く。
 * process では {@link #install} が {@code System.out} と {@code System.err} も同じ出力へ替える（driver・JVM の行も同じ守りを通り、
 * 証拠の行が最後の行になる）。
 */
final class MigratorConsole {

    private final RedactingOutputStream redacting;
    private final PrintStream out;

    MigratorConsole(OutputStream delegate, SecretRedactor redactor) {
        this.redacting = new RedactingOutputStream(delegate, redactor);
        this.out = new PrintStream(redacting, true, StandardCharsets.UTF_8);
    }

    /** process の stdout・stderr をこの出力に替える。 */
    static MigratorConsole install(SecretRedactor redactor) {
        MigratorConsole console = new MigratorConsole(new FileOutputStream(FileDescriptor.out), redactor);
        System.setOut(console.out);
        System.setErr(console.out);
        return console;
    }

    /** 1行を書く。 */
    void println(String line) {
        out.println(line);
    }

    /** 残りを書いて出し切る。 */
    void finish() {
        out.flush();
        try {
            redacting.finish();
        } catch (IOException closed) {
            // 出力先が閉じている。終了 code で結果を伝える
        }
    }
}
