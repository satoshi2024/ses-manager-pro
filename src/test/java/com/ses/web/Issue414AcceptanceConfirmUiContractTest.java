package com.ses.web;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/** #414: 検収の状態遷移は確認ダイアログを経て、取消は理由を送る。 */
class Issue414AcceptanceConfirmUiContractTest {

    @Test
    void 提出検収再提出は確認し取消は理由必須で送る() throws IOException {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/acceptance.js"),
                StandardCharsets.UTF_8);
        assertThat(js).contains("confirmAcceptanceAction(btn, 'acceptance.btn.submit'",
                "confirmAcceptanceAction(btn, 'acceptance.btn.accept'",
                "confirmAcceptanceAction(btn, 'acceptance.btn.resubmit'",
                "acceptance.cancelReasonPrompt", "reason: result.value.trim()");
        assertThat(js).doesNotContain("{ reason: '' }");

        String controller = Files.readString(
                Path.of("src/main/java/com/ses/controller/api/AcceptanceApiController.java"),
                StandardCharsets.UTF_8);
        assertThat(controller).contains("error.acceptance.cancelReasonRequired",
                "error.acceptance.cancelReasonTooLong");
    }
}
