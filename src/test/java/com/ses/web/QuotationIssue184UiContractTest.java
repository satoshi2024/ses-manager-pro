package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #184 期限切れバッジが下書き・提出済だけに表示されることの回帰テスト。 */
class QuotationIssue184UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main/resources").resolve(relative), StandardCharsets.UTF_8);
    }


    @Test
    void 期限切れバッジは下書きと提出済だけに表示される() throws Exception {
        String js = read("static/js/modules/quotation.js");
        assertThat(js).contains("(q.status === '下書き' || q.status === '提出済')",
                "q.validUntil && q.validUntil < todayStr");
        // ステータスを見ない旧判定が残っていない
        assertThat(js).doesNotContain("const expired = q.validUntil");
    }

}
