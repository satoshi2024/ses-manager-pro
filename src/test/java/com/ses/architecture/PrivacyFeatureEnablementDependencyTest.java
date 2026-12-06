package com.ses.architecture;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@code com.ses.privacy} は {@code com.ses.featureenablement.service} を参照しない（ENT-FE-C4。c3b P3-7）。機能の開放の設定の検査
 * （{@code FeatureEnablementSettingRules}）は本人請求の値の規則（{@code PrivacyDsarRules}）を参照するため、逆向きの参照は循環になる。文字の
 * 規則のように両方が使う物は {@code com.ses.common} に置く。
 */
class PrivacyFeatureEnablementDependencyTest {

    private static final Path PRIVACY = Paths.get("src/main/java/com/ses/privacy");
    private static final String FORBIDDEN = "com.ses.featureenablement.service";

    @Test
    void privacyは機能の開放のserviceを参照しない() throws IOException {
        List<String> violations = new ArrayList<>();
        int scanned = 0;
        try (Stream<Path> stream = Files.walk(PRIVACY)) {
            for (Path file : stream.filter(path -> path.toString().endsWith(".java")).sorted().toList()) {
                scanned++;
                if (JavaSourceText.withoutComments(Files.readString(file, StandardCharsets.UTF_8)).contains(FORBIDDEN)) {
                    violations.add(PRIVACY.relativize(file).toString().replace('\\', '/'));
                }
            }
        }
        assertThat(scanned).isGreaterThan(100);
        assertThat(violations).as("循環になる参照。共用する規則は com.ses.common へ移す").isEmpty();
    }
}
