package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** #455: 存在しない候補者でトーストが重複せず、操作ボタンが無効のままである契約。 */
class CandidateDetailNotFoundContractTest {

    @Test
    void detailFailureDoesNotStackToastsAndStageButtonStartsDisabled() throws Exception {
        String js = Files.readString(Path.of("src/main/resources/static/js/modules/candidate.js"));
        // 履歴取得は詳細成功時のみ（初期表示で並行に呼ばない）
        assertTrue(js.contains("renderCandidateDetail(res.data);\n                loadCandidateActivities();"));
        // HTTPエラー時はグローバル通知に任せ、通信失敗時のみローカルで出す
        assertTrue(js.contains("if (!err || !err.status)"));
        assertTrue(js.contains("$('#btn-change-stage').prop('disabled', false)"));
        String html = Files.readString(Path.of("src/main/resources/templates/candidate/detail.html"));
        assertTrue(html.contains("id=\"btn-change-stage\""));
        assertTrue(html.contains("data-bs-target=\"#stageModal\" disabled"));
        assertFalse(html.contains("data-bs-target=\"#stageModal\">"));
    }
}
