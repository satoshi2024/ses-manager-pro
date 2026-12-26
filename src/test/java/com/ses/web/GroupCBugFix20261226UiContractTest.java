package com.ses.web;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 結合テストR6 グループC（面談・労務・UI）の回帰。
 * #1347 結果メモの未保存確認、#1467 候補者候補の403回避、
 * #1474 メール再送の二度押し、#1477 選択中ボタンの配色、#1478 順序表示。
 */
class GroupCBugFix20261226UiContractTest {

    private static String read(String relative) throws Exception {
        return Files.readString(Path.of("src/main", relative), StandardCharsets.UTF_8);
    }

    @Test
    void 結果メモは実施済のときだけ未保存確認から除く() throws Exception {
        String js = read("resources/static/js/modules/interview.js");
        // 確定・不参加・取消は結果メモを受け付けないので、書いた分も確認対象に残す。
        assertThat(js).contains("action === 'complete' ? ['resultMemo'] : []");
        assertThat(js).doesNotContain(": ['resultMemo'];");
    }

    @Test
    void 候補者候補はメニューを持つ人だけ読みに行く() throws Exception {
        String html = read("resources/templates/interview/list.html");
        assertThat(html).contains("th:data-can-view-candidates=")
                .contains("allowedMenus.contains('candidate')");
        String js = read("resources/static/js/modules/interview.js");
        assertThat(js).contains("dataset.canViewCandidates === 'true'");
        assertThat(js).contains("unavailableParticipantTypes.has(type.value)) return;");
    }

    @Test
    void メール送信はボタンを止めてから始める() throws Exception {
        String js = read("resources/static/js/modules/interview.js");
        // 送信は関数で受け取り、止めた後にだけ始める（Promise先行作成だと二度押しを止められない）。
        assertThat(js).contains("function withBusy(buttons, start)");
        assertThat(js).contains("promise = start();");
        // 「もう一度送る」も押されたボタン自体を止める。
        assertThat(js).contains("sendMail(m.mailKind, [m.participantId], btn);");
        assertThat(js).contains("const buttons = [byId('btn-mail-send'), sourceButton]");
        assertThat(js).doesNotContain("withBusy(byId('btn-mail-send'),\n            SES.api.post");
    }

    @Test
    void 選択中の絞り込みボタンは両配色で読める() throws Exception {
        String css = read("resources/static/css/common.css");
        assertThat(css).contains("[data-bs-theme=\"dark\"] .content-area .btn-outline-info.active");
        assertThat(css).contains("[data-bs-theme=\"light\"] .content-area .btn-outline-info.active");
        // 選択中は白字・濃い青背景（字と背景が同系色にならない）。
        int dark = css.indexOf(".btn-outline-info.active");
        assertThat(css.substring(dark, dark + 500)).contains("color: #ffffff !important");
    }

    @Test
    void 補った課題の順序に整数の最大値を出さない() throws Exception {
        String caseService = read(
                "java/com/ses/service/lifecycle/impl/LifecycleCaseServiceImpl.java");
        String taskService = read(
                "java/com/ses/service/lifecycle/impl/LifecycleTaskServiceImpl.java");
        assertThat(caseService).doesNotContain(
                "putIfAbsent(\"LABOR_CONDITION_NOTICE_DELIVERY\", Integer.MAX_VALUE)");
        assertThat(caseService).contains("nextStepOrder");
        assertThat(taskService).contains("nextStepOrder");
    }
}
