package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 日付入力の初期値を {@code new Date().toISOString().substring(0, 10)} で作ると
 * UTCの日付になり、日本時間0:00〜8:59は前日が入る（#296、資産の貸与・返却・棚卸し開始日）。
 * 当日の初期値は共通の {@code SES.util.getLocalDateString()}（ローカル日付）を使うこと。
 */
class LocalDateInitialValueGuardTest {

    private static final Path STATIC_ROOT = Path.of("src", "main", "resources", "static");
    /** 現在時刻をUTC日付文字列へ切り取る書き方（空白の有無を問わない）。 */
    private static final Pattern UTC_TODAY = Pattern.compile(
            "new\\s+Date\\(\\s*\\)\\s*\\.toISOString\\(\\s*\\)\\s*\\.(?:substring|slice)\\(\\s*0\\s*,\\s*10\\s*\\)");

    @Test
    void 日付初期値にUTCの日付を使わない() throws IOException {
        List<String> offenders = new ArrayList<>();
        try (Stream<Path> files = Files.walk(STATIC_ROOT)) {
            for (Path file : files.filter(p -> p.toString().endsWith(".js")).toList()) {
                if (file.toString().replace('\\', '/').contains("/lib/")) {
                    continue;
                }
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (UTC_TODAY.matcher(lines.get(i)).find()) {
                        offenders.add(STATIC_ROOT.relativize(file) + ":" + (i + 1));
                    }
                }
            }
        }
        assertThat(offenders)
                .as("日付の初期値は SES.util.getLocalDateString()（ローカル日付）を使うこと: %s", offenders)
                .isEmpty();
    }

    @Test
    void 検出規則は既知の誤用を検出する() {
        assertThat(UTC_TODAY.matcher("$('#d').val(new Date().toISOString().substring(0, 10));").find()).isTrue();
        assertThat(UTC_TODAY.matcher("const today = new Date().toISOString().slice(0,10);").find()).isTrue();
        assertThat(UTC_TODAY.matcher("$('#d').val(SES.util.getLocalDateString());").find()).isFalse();
        // タイムスタンプとしての toISOString() 自体は対象外。
        assertThat(UTC_TODAY.matcher("serverRefreshAt: new Date().toISOString()").find()).isFalse();
    }
}
