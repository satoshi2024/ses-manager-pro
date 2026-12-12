package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** #237 機能の開放ページタイトルのアプリ名二重表示の回帰テスト。 */
class FeatureEnablementPageTitleIssue237UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void ページタイトルにアプリ名を含めない() throws Exception {
        // layout/base.html が「画面名 | アプリ名」を組み立てるため、画面名側にアプリ名を入れると二重になる。
        assertThat(read("templates/layout/base.html")).contains("layout:title-pattern=\"$CONTENT_TITLE | $LAYOUT_TITLE\"");
        for (String bundle : List.of("messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties")) {
            String messages = read(bundle);
            String pageTitle = messages.lines()
                    .filter(line -> line.startsWith("featureEnablement.pageTitle="))
                    .findFirst().orElseThrow();
            assertThat(pageTitle).as(bundle).doesNotContain("SES Manager Pro", "SES管理プロ");
        }
        assertThat(read("messages.properties")).contains("featureEnablement.pageTitle=機能の開放\n");
    }
}
