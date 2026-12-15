package com.ses.report;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/** #363: error.managementReport.* が未登録だと汎用文言に化けるため、全keyの4言語登録を固定する。 */
class ManagementReportMessageKeysTest {

    // 4段以上のキー（error.managementReport.validation.*）も途中で切らずに拾う。
    // 段ごとに英数字を要求するので、文末や連結式の末尾の「.」はキーに含まれない。
    private static final Pattern KEY_PATTERN = Pattern.compile(
            "error\\.managementReport\\.[A-Za-z0-9]+(?:\\.[A-Za-z0-9]+)*");

    @Test
    void コードが投げる全errorKeyが4言語bundleに登録されている() throws IOException {
        Set<String> usedKeys = new TreeSet<>();
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
                Matcher matcher = KEY_PATTERN.matcher(Files.readString(file, StandardCharsets.UTF_8));
                while (matcher.find()) {
                    usedKeys.add(matcher.group());
                }
            }
        }
        assertThat(usedKeys).isNotEmpty();
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties properties = new Properties();
            try (var reader = new InputStreamReader(
                    Files.newInputStream(Path.of("src/main/resources", bundle)), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            for (String key : usedKeys) {
                assertThat(properties.getProperty(key))
                        .as("%s に %s が登録されていること", bundle, key)
                        .isNotBlank();
            }
        }
    }
}
