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

import static org.assertj.core.api.Assertions.assertThat;

/** #368: 定期管理レポート画面の文言keyが4言語すべてに登録されていることを固定する。 */
class ManagementReportUiMessageKeysTest {

    // error.managementReport.*（サーバ側の失敗文言key）の部分文字列を画面keyと誤認しない
    private static final Pattern KEY_PATTERN =
            Pattern.compile("(?<![A-Za-z0-9_.])managementReport\\.[A-Za-z0-9]+(?:\\.[A-Za-z0-9_-]+)?");

    @Test
    void 画面が使う全keyが4言語bundleに登録されている() throws IOException {
        Set<String> usedKeys = new TreeSet<>();
        for (String file : new String[]{
                "src/main/resources/static/js/modules/management-reports.js",
                "src/main/resources/templates/management-reports/index.html"}) {
            Matcher matcher = KEY_PATTERN.matcher(
                    Files.readString(Path.of(file), StandardCharsets.UTF_8));
            while (matcher.find()) {
                usedKeys.add(matcher.group());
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

    /**
     * #1214付随: 失敗項目の分類「未提供」と、定期実行の直近の失敗（文言keyで保存）が
     * 表示言語で訳されること。key・日本語がそのまま英韓画面に出ていた。
     */
    @Test
    void 失敗項目の分類と直近の失敗が表示言語で訳される() throws IOException {
        String js = Files.readString(
                Path.of("src/main/resources/static/js/modules/management-reports.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("'未提供': 'managementReport.factType.UNAVAILABLE'")
                .contains("reportScheduleFailureLabel(schedule.lastErrorMessage)");
        for (String bundle : new String[]{"messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            Properties properties = new Properties();
            try (var reader = new InputStreamReader(
                    Files.newInputStream(Path.of("src/main/resources", bundle)), StandardCharsets.UTF_8)) {
                properties.load(reader);
            }
            assertThat(properties.getProperty("managementReport.factType.UNAVAILABLE"))
                    .as("%s に未提供の分類文言があること", bundle).isNotBlank();
            assertThat(properties.getProperty("error.managementReport.scheduleGenerationFailed"))
                    .as("%s に直近の失敗の文言があること", bundle).isNotBlank();
        }
    }

    @Test
    void 管理者の判定は表示言語に依存しない() throws IOException {
        // #552: currentRoleName は表示言語で翻訳されるため（?lang=en では Administrator）、ロール名の文字列比較で判定しない
        String html = Files.readString(Path.of("src/main/resources/templates/management-reports/index.html"),
                StandardCharsets.UTF_8);
        assertThat(html).doesNotContain("currentRoleName == '管理者'")
                .contains("data-admin=${#authorization.expression('hasRole(''管理者'')')}")
                .doesNotContain("<th>状態</th>").doesNotContain("<th>分類</th>").doesNotContain("<th>section</th>");
    }
}
