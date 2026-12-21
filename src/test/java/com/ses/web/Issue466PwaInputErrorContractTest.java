package com.ses.web;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #466: オンライン即時送信への入力エラー（400/422）は同期キューへERRORとして残さず
 * 呼び出し側へ返し、オフライン再送時の入力エラーは黙って消さずERRORとして残す。
 * flushは1件の失敗で別aggregateまで止めない。
 */
@DisplayName("#466 PWA入力エラー処理 contract")
class Issue466PwaInputErrorContractTest {

    private static String read(String path) throws Exception {
        return Files.readString(Path.of("src/main/resources", path), StandardCharsets.UTF_8);
    }

    @Test
    @DisplayName("即時送信の400/422はキューから除去して例外で返し、再送時はmarkErrorする")
    void immediateInputErrorIsNotQueuedAsError() throws Exception {
        String js = read("static/js/pwa-queue.js");
        assertTrue(js.contains("sendRecord(record, { immediate: true })"),
                "request()の即時送信であることを伝えること");
        assertTrue(js.contains("options.immediate && (response.status === 400 || response.status === 422)"),
                "即時送信の入力エラーだけを特別扱いすること");
        assertTrue(js.contains("inputError.inputError = true"), "入力エラーとして呼び出し側へ返すこと");
        assertTrue(js.contains("await markError(record, message, ticket, claim)"),
                "再送時の失敗はERRORとして残すこと（黙って消さない）");
    }

    @Test
    @DisplayName("flushは1件の失敗で後続の別aggregateを止めない")
    void flushContinuesAfterRecordFailure() throws Exception {
        String js = read("static/js/pwa-queue.js");
        int flushStart = js.indexOf("async function flush(countedIds = null)");
        String flush = js.substring(flushStart, js.indexOf("async function resume()", flushStart));
        assertTrue(flush.contains("catch (error)"), "record単位で失敗を受けること");
        assertTrue(flush.contains("blocked.add(record.resourceKey)"),
                "失敗したaggregateの後続だけを止めること");
    }

    @Test
    @DisplayName("マイ勤怠は開始・終了未入力と休憩負値を送信前に止め、サーバー入力エラーをトースト表示する")
    void myTimesheetValidatesAndShowsError() throws Exception {
        String js = read("static/js/modules/my-timesheet.js");
        assertTrue(js.contains("!body.startTime || !body.endTime"), "開始・終了必須を画面で検証すること");
        assertTrue(js.contains("body.breakMinutes < 0"), "休憩の負値を画面で検証すること");
        assertTrue(js.contains("catch(err => SES.toast.error"), "入力エラーをトーストで表示すること");
    }
}
