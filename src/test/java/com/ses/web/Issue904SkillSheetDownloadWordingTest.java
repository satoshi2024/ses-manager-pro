package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * #904: スキルシートは実際に PDF を生成・ダウンロードするので、完了トーストに
 * 「モック」と付けない契約（4言語とも）。
 *
 * <p>横扫の結果、他のモック表記（モックモードで利用不可の案内、テスト用連携
 * プロバイダ、SMTP 未設定時のドライラン）は実態どおりのため対象外。
 */
class Issue904SkillSheetDownloadWordingTest {

    private static String value(String bundle) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(
                Path.of("src/main/resources", bundle), StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties.getProperty("ai.skillsheet.downloadStarted");
    }

    @Test
    void ダウンロード開始トーストにモック表記が無い() throws IOException {
        Map<String, String> expected = Map.of(
                "messages.properties", "PDFのダウンロードを開始しました",
                "messages_en.properties", "PDF download started",
                "messages_ko.properties", "PDF 다운로드를 시작했습니다",
                "messages_zh_CN.properties", "已开始下载PDF");
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            assertThat(value(entry.getKey())).as(entry.getKey()).isEqualTo(entry.getValue());
        }
    }
}
