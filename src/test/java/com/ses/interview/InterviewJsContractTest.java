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

    @Test
    void 空一覧と候補日なしは文で知らせる() throws IOException {
        String js = js();
        // #1315: 「—」だけにしない。
        assertThat(js).contains("t('interview.empty')").contains("t('interview.slotsEmpty')");
    }

    @Test
    void 候補者の段階変更は版を送る() throws IOException {
        // #1319: expectedVersion が無いと 400 で段階が進まない。
        assertThat(js()).contains("expectedVersion: c.version");
    }

    @Test
    void 参加者の不完全な行を黙って捨てない() throws IOException {
        String js = js();
        // #1329: filter で落とさず保存前に知らせる。
        assertThat(js).doesNotContain(".filter(p => p.participantType === 'OTHER'")
                .contains("validateParticipants()")
                .contains("error.interview.participantNameRequired")
                .contains("error.interview.participantPersonRequired");
    }

    @Test
    void 対象未選択と二重押しと未保存変更を止める() throws IOException {
        String js = js();
        // #1328 / #1332 / #1347
        assertThat(js).contains("error.interview.subjectRequired")
                .contains("const saveButton = event.currentTarget")
                .contains("withBusy(saveButton")
                .contains("confirmDiscardIfDirty(exclude)")
                .contains("interview.unsavedChanges");
    }

    @Test
    void 詳細の題と状態と対象固定と候補日制限() throws IOException {
        String js = js();
        // #1349 / #1348 / #1354 / #1318
        assertThat(js).contains("t('interview.detail')")
                .contains("iv-status-badge")
                .contains("byId('iv-subject-id').disabled = true")
                .contains("r.status !== 'ADJUSTING'")
                .contains("['DONE', 'CANCELLED', 'NO_SHOW'].includes(r.status)");
    }

    @Test
    void 一覧は名前と主催者で絞り込めて主催者列がある() throws IOException {
        String js = js();
        String html = Files.readString(Path.of(
                "src/main/resources/templates/interview/list.html"), StandardCharsets.UTF_8);
        // #1345
        assertThat(js).contains("add('subjectName', 'iv-filter-subject-name')")
                .contains("add('organizerUserId', 'iv-filter-organizer')")
                .contains("r.organizerName");
        assertThat(html).contains("id=\"iv-filter-subject-name\"")
                .contains("id=\"iv-filter-organizer\"")
                .contains("#{interview.organizer}");
    }

    @Test
    void 入力欄の上限と必須印と選択中ボタンの色() throws IOException {
        String html = Files.readString(Path.of(
                "src/main/resources/templates/interview/list.html"), StandardCharsets.UTF_8);
        String css = Files.readString(Path.of(
                "src/main/resources/static/css/common.css"), StandardCharsets.UTF_8);
        // #1331 / #1328 / #1346
        assertThat(html).contains("id=\"iv-location\" type=\"text\" maxlength=\"500\"")
                .contains("maxlength=\"1000\"")
                .contains("text-danger\">*</span>");
        assertThat(css).contains("[data-bs-theme=\"light\"] .content-area .btn-outline-primary.active")
                .contains("[data-bs-theme=\"dark\"] .content-area .btn-outline-primary.active");
    }

    @Test
    void 面談テンプレートでは面談用変数を案内する() throws IOException {
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/email-template.js"), StandardCharsets.UTF_8);
        // #1371
        assertThat(js).contains("emailTemplate.hint.variablesInterview")
                .contains("updateVariableHint");
    }

    @Test
    void カレンダー連携は出す項目を保存し状態とOAuth結果を出す() throws IOException {
        // #1400 / #1408
        String js = Files.readString(Path.of(
                "src/main/resources/static/js/modules/profile-calendar.js"), StandardCharsets.UTF_8);
        String html = Files.readString(Path.of(
                "src/main/resources/templates/profile-calendar/index.html"), StandardCharsets.UTF_8);
        assertThat(js).contains("SES.api.put('/api/profile/calendar-connections/subscription'")
                .contains("showSubscriptionState(sub.enabled)")
                .contains("calendar.subscriptionEnabled")
                .contains("calendar.errorDenied")
                .contains("calendar.errorConfig")
                .contains("calendar.errorProvider")
                .contains("calendar.connected")
                .contains("history.replaceState");
        assertThat(html).contains("id=\"subscription-state\"")
                .contains("id=\"calendar-oauth-result\"");
    }

    @Test
    void 候補日は読み込み中と失敗を空白にしない() throws IOException {
        // #1410
        assertThat(js()).contains("interview.slotsLoading")
                .contains("interview.slotsLoadFailed");
    }
}
