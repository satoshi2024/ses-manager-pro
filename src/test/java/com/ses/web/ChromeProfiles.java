package com.ses.web;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;

/**
 * 実 Chrome の試験が使った一時の profile の片付け。
 *
 * <p>Chrome の本体の process の終了を待っても、子の process が profile の中の file を消している最中のことがある。
 * {@link Files#walk} の走査中に file が消えると {@link UncheckedIOException}（{@code NoSuchFileException}）になり、
 * {@code finally} の中で投げると試験の本体の失敗を隠す。少し待ってやり直し、それでも残る物は諦める（片付けは
 * best effort で、試験の成否を決めない。Windows での終了直後の lock も同じ）。</p>
 */
final class ChromeProfiles {

    private static final int ATTEMPTS = 5;
    private static final long RETRY_WAIT_MILLIS = 200;

    private ChromeProfiles() {
    }

    static void deleteQuietly(Path directory) {
        for (int attempt = 0; attempt < ATTEMPTS && directory != null && Files.exists(directory); attempt++) {
            try (var paths = Files.walk(directory)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (IOException ignored) {
                        // 消せない物（lock 等）は残す
                    }
                });
                return;
            } catch (IOException | UncheckedIOException retry) {
                try {
                    Thread.sleep(RETRY_WAIT_MILLIS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }
    }
}
