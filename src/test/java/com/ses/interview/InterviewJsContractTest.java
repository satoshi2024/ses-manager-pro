package com.ses.interview;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 面談画面JSの契約（中9〜11）: 新規で前の入力を残さない、編集で回数を1に戻さない、
 * 段階は現在より前のときだけ進め、失敗を画面に出す。
 */
class InterviewJsContractTest {

    private String js() throws IOException {
        return Files.readString(Path.of(
                "src/main/resources/static/js/modules/interview.js"), StandardCharsets.UTF_8);
    }

    @Test
    void 新規登録では前の面談の入力を全て消す() throws IOException {
        String js = js();
        int start = js.indexOf("function resetForm()");
        int end = js.indexOf("function openDetail(", start);
        assertThat(start).isGreaterThanOrEqualTo(0);
        assertThat(end).isGreaterThan(start);
        String reset = js.substring(start, end);
        for (String id : new String[]{"iv-subject-id", "iv-worker-requested-date", "iv-start", "iv-end",
                "iv-location", "iv-meeting-url", "iv-internal-memo", "iv-slot-start"}) {
            assertThat(reset).as(id).contains("set('" + id + "', '')");
        }
        // 参加者は入力欄ではなく行の入れ物（iv-participants）なので、空の一覧で描き直して消す。
        assertThat(reset).contains("renderParticipants([])")
                .contains("document.getElementById('iv-worker-requested').checked = false")
                .contains("showWarnings([])");
        assertThat(js).contains("resetForm();");
    }

    @Test
    void 編集では回数を保つ() throws IOException {
        // 回数は入力欄の値を送り、開いたときに保存済みの回数を欄へ入れる。
        assertThat(js()).contains("roundNo: Number(value('iv-round-no')) || 1")
                .contains("set('iv-round-no', r.roundNo || 1)")
                .doesNotContain("roundNo: 1,");
    }

    @Test
    void 段階は現在より前のときだけ進め失敗を出す() throws IOException {
        String js = js();
        assertThat(js).contains("proposalIndex >= 0 && proposalIndex < proposalStages.indexOf('一次面接')")
                .contains("candidateIndex >= 0 && candidateIndex < candidateStages.indexOf('一次面談')")
                .contains("/api/proposals/${r.subjectId}/detail")
                .doesNotContain(".catch(() => {})");
    }
}
