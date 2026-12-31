package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * CSV取込のサイズ上限案内の画面契約（#1664）。
 * 上限（10MB）超過は送る前に理由と分け方を示し、文言は4言語そろえる。
 * 個別上限が小さい取込（賃金CSV・祝日CSV）は従来の個別案内を維持する。
 */
class CsvUploadSizeGuardContractTest {

    private static final Path RESOURCES = Path.of("src/main/resources");

    private static String read(String relative) throws IOException {
        return Files.readString(RESOURCES.resolve(relative), StandardCharsets.UTF_8);
    }

    @Test
    void 銀行明細と比較と予算と要員と健康のCSV取込は10MB超過を送る前に案内する() throws IOException {
        for (String js : new String[]{
                "static/js/modules/gl-bank-statements.js",
                "static/js/modules/gl-comparison.js",
                "static/js/modules/management-accounting.js",
                "static/js/modules/engineer.js",
                "static/js/modules/health.js"}) {
            assertThat(read(js)).as(js)
                    .contains("10 * 1024 * 1024", "error.import.csvTooLarge");
        }
        // 健康は健診・ストレスチェックの2入口とも守る
        String health = read("static/js/modules/health.js");
        assertThat(health.split("error\\.import\\.csvTooLarge", -1)).hasSize(3);
    }

    @Test
    void 上限案内の文言は4言語そろい銀行明細画面にも上限を出す() throws IOException {
        for (String messages : new String[]{
                "messages.properties", "messages_en.properties",
                "messages_ko.properties", "messages_zh_CN.properties"}) {
            assertThat(read(messages)).as(messages)
                    .contains("error.import.csvTooLarge=", "gl.bank.csvSizeHint=");
        }
        assertThat(read("templates/general-ledger/bank-statements.html"))
                .contains("gl.bank.csvSizeHint");
    }
}
