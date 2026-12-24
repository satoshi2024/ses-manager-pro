package com.ses.service.ai;

import com.ses.config.AiConfig;
import com.ses.entity.AuditLog;
import com.ses.mapper.AuditLogMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;

/**
 * #724 AI-06 通常用途の利用上限。計数は既存監査（ATTEMPT/RESULT行）の集計で判定する。
 * 現在時刻は2026-03-15 12:00 JSTに固定する。
 */
class AiOrdinaryUsageLimitGuardTest {

    private static final Clock CLOCK = Clock.fixed(
            Instant.parse("2026-03-15T03:00:00Z"), ZoneId.of("Asia/Tokyo"));
    private static final LocalDateTime TODAY = LocalDateTime.of(2026, 3, 15, 10, 0);
    private static final LocalDateTime EARLIER_THIS_MONTH = LocalDateTime.of(2026, 3, 2, 10, 0);

    private static AiConfig config(long daily, long monthly, int userDaily) {
        AiConfig config = new AiConfig();
        config.getUsageLimit().setTenantDailyTokens(daily);
        config.getUsageLimit().setTenantMonthlyTokens(monthly);
        config.getUsageLimit().setUserDailyRequests(userDaily);
        return config;
    }

    private static AuditLog result(String tenant, LocalDateTime at, String afterState) {
        AuditLog row = new AuditLog();
        row.setApplicationCode(AiExternalSendAuditor.APPLICATION_RESULT);
        row.setUri("ai-external-send://host/CHAT?provider=gemini&tenant=" + tenant + "&le=7");
        row.setBeforeState("decision=ordinary-external-send;digest=-;purpose=CHAT;model=m");
        row.setAfterState(afterState);
        row.setCreatedAt(at);
        return row;
    }

    private static AuditLog attempt(Long userId, String username, LocalDateTime at) {
        AuditLog row = new AuditLog();
        row.setApplicationCode(AiExternalSendAuditor.APPLICATION_ATTEMPT);
        row.setUri("ai-external-send://host/CHAT?provider=gemini&tenant=tenant-a&le=7");
        row.setBeforeState("decision=ordinary-external-send;digest=-;purpose=CHAT;model=m");
        row.setAfterState("bytes=100;upperYen=-;dayYen=-;monthYen=-");
        row.setHumanUserId(userId);
        row.setUsername(username);
        row.setCreatedAt(at);
        return row;
    }

    private static AiOrdinaryUsageLimitGuard guard(AiConfig config, List<AuditLog> rows) {
        AuditLogMapper mapper = mock(AuditLogMapper.class);
        when(mapper.selectOrdinaryAiExternalSendForLimits(any(), any(), any(), any(), any())).thenReturn(rows);
        return new AiOrdinaryUsageLimitGuard(config, mapper, CLOCK);
    }

    @Test
    void tenant日次token上限を超えると拒否する() {
        AiOrdinaryUsageLimitGuard guard = guard(config(1_000, 0, 0), List.of(
                result("tenant-a", TODAY,
                        "outcome=RESPONSE_RECEIVED;reason=SUCCEEDED;bytes=100;inTok=600;outTok=300;thinkTok=-;totTok=900;yen=-;yenState=MEASURED;ms=10")));
        var ex = assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100));
        assertEquals(AiOrdinaryUsageLimitGuard.REASON_TENANT_DAILY, ex.reasonCode());
    }

    @Test
    void tenant月次token上限は月初からの累計で判定する() {
        AiOrdinaryUsageLimitGuard guard = guard(config(0, 1_000, 0), List.of(
                result("tenant-a", EARLIER_THIS_MONTH,
                        "outcome=RESPONSE_RECEIVED;reason=SUCCEEDED;bytes=100;inTok=600;outTok=300;thinkTok=-;totTok=900;yen=-;yenState=MEASURED;ms=10")));
        var ex = assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100));
        assertEquals(AiOrdinaryUsageLimitGuard.REASON_TENANT_MONTHLY, ex.reasonCode());
    }

    @Test
    void 他tenantの実績は数えない() {
        AiOrdinaryUsageLimitGuard guard = guard(config(1_000, 1_000, 0), List.of(
                result("tenant-b", TODAY,
                        "outcome=RESPONSE_RECEIVED;reason=SUCCEEDED;bytes=100;inTok=900;outTok=900;thinkTok=-;totTok=1800;yen=-;yenState=MEASURED;ms=10")));
        guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100).close();
    }

    @Test
    void usageが無い結果行はbyte数と出力上限で見積もる() {
        // totTok=- の行: bytes=800 + CHAT出力上限1024 = 1824 として数える
        AiOrdinaryUsageLimitGuard guard = guard(config(1_000, 0, 0), List.of(
                result("tenant-a", TODAY,
                        "outcome=MAY_HAVE_BEEN_SENT;reason=PROVIDER_ERROR;bytes=800;inTok=-;outTok=-;thinkTok=-;totTok=-;yen=-;yenState=NOT_MEASURED;ms=10")));
        var ex = assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 10, 10));
        assertEquals(AiOrdinaryUsageLimitGuard.REASON_TENANT_DAILY, ex.reasonCode());
    }

    @Test
    void 利用者日次回数上限を超えると拒否する() {
        AiOrdinaryUsageLimitGuard guard = guard(config(0, 0, 2), List.of(
                attempt(1L, "user", TODAY), attempt(1L, "user", TODAY),
                attempt(2L, "other", TODAY)));
        var ex = assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100));
        assertEquals(AiOrdinaryUsageLimitGuard.REASON_USER_DAILY, ex.reasonCode());
        // 別利用者はまだ送れる
        guard.checkAndReserve("tenant-a", 2L, "other", "CHAT", 100, 100).close();
    }

    @Test
    void 設定検査で止まった未送信はtoken上限も利用者回数も消費しない() {
        // #1189 NOT_STARTED のRESULT（見積り対象のbytes付き）と対応ATTEMPTは数えない。
        AuditLog notStartedResult = result("tenant-a", TODAY,
                "outcome=NOT_STARTED;reason=CONFIGURATION_ERROR;bytes=800;inTok=-;outTok=-;"
                        + "thinkTok=-;totTok=-;yen=-;yenState=NOT_MEASURED;ms=1");
        notStartedResult.setIdempotencyKey("attempt-not-started");
        AuditLog notStartedAttempt = attempt(1L, "user", TODAY);
        notStartedAttempt.setIdempotencyKey("attempt-not-started");
        AiOrdinaryUsageLimitGuard guard = guard(config(1_000, 1_000, 1),
                List.of(notStartedAttempt, notStartedResult));
        guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100).close();
    }

    @Test
    void 送信中の予約も上限判定に含める() {
        AiOrdinaryUsageLimitGuard guard = guard(config(1_000, 0, 0), List.of());
        var first = guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 400, 400);
        assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 400, 400));
        first.close();
        guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 400, 400).close();
    }

    /** 監査行が後から増える状況（送信中）を再現するguard。rowsは呼出のたびに複写して返す。 */
    private static AiOrdinaryUsageLimitGuard dynamicGuard(AiConfig config, List<AuditLog> rows) {
        AuditLogMapper mapper = mock(AuditLogMapper.class);
        when(mapper.selectOrdinaryAiExternalSendForLimits(any(), any(), any(), any(), any()))
                .thenAnswer(invocation -> {
                    synchronized (rows) {
                        return List.copyOf(rows);
                    }
                });
        return new AiOrdinaryUsageLimitGuard(config, mapper, CLOCK);
    }

    private static AuditLog attemptWithId(String attemptId) {
        AuditLog row = attempt(1L, "user", TODAY);
        row.setIdempotencyKey(attemptId);
        return row;
    }

    @Test
    void ATTEMPT記録済みの送信中予約を利用者回数で二重に数えない() {
        // #869 上限2。1件目が送信中（予約＋ATTEMPT行あり）でも2件目は通り、3件目だけ断る。
        List<AuditLog> rows = new java.util.ArrayList<>();
        AiOrdinaryUsageLimitGuard guard = dynamicGuard(config(0, 0, 2), rows);
        var first = guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100, "attempt-1");
        rows.add(attemptWithId("attempt-1"));
        var second = guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100, "attempt-2");
        rows.add(attemptWithId("attempt-2"));
        var ex = assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100, "attempt-3"));
        assertEquals(AiOrdinaryUsageLimitGuard.REASON_USER_DAILY, ex.reasonCode());
        first.close();
        second.close();
    }

    @Test
    void RESULT記録済みの送信中予約をtenantTokenで二重に数えない() {
        // #869 日次上限1000。1件目はRESULT記録済み（実績900）だが予約解放前。
        // 見積り100の2件目はちょうど上限で通り、101以上は断る。
        List<AuditLog> rows = new java.util.ArrayList<>();
        AiOrdinaryUsageLimitGuard guard = dynamicGuard(config(1_000, 1_000, 0), rows);
        var first = guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 400, 400, "attempt-1");
        AuditLog result = result("tenant-a", TODAY,
                "outcome=RESPONSE_RECEIVED;reason=SUCCEEDED;bytes=400;inTok=600;outTok=300;thinkTok=-;totTok=900;yen=-;yenState=MEASURED;ms=10");
        result.setIdempotencyKey("attempt-1");
        rows.add(result);
        var second = guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 50, 50, "attempt-2");
        assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 51, 50, "attempt-3"));
        first.close();
        second.close();
    }

    @Test
    void 同時送信でも上限の枠までは全て通り超えた分だけ断る() throws Exception {
        // #869 上限10へ10件同時送信（予約直後にATTEMPT行が書かれる実経路の再現）。
        // 二重計数があると上限手前でも429になる。11件目だけが断られること。
        List<AuditLog> rows = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        AiOrdinaryUsageLimitGuard guard = dynamicGuard(config(0, 0, 10), rows);
        int concurrent = 10;
        var pool = java.util.concurrent.Executors.newFixedThreadPool(concurrent);
        var start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<AiOrdinaryUsageLimitGuard.Reservation>> futures =
                new java.util.ArrayList<>();
        for (int i = 0; i < concurrent; i++) {
            String attemptId = "attempt-" + i;
            futures.add(pool.submit(() -> {
                start.await();
                var reservation = guard.checkAndReserve(
                        "tenant-a", 1L, "user", "CHAT", 100, 100, attemptId);
                rows.add(attemptWithId(attemptId));
                return reservation;
            }));
        }
        start.countDown();
        List<AiOrdinaryUsageLimitGuard.Reservation> held = new java.util.ArrayList<>();
        for (var future : futures) {
            held.add(future.get(30, java.util.concurrent.TimeUnit.SECONDS));
        }
        pool.shutdown();
        assertEquals(concurrent, held.size());
        var ex = assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100, "attempt-11"));
        assertEquals(AiOrdinaryUsageLimitGuard.REASON_USER_DAILY, ex.reasonCode());
        held.forEach(AiOrdinaryUsageLimitGuard.Reservation::close);
    }

    @Test
    void 上限が全て無効なら集計クエリをしない() {
        AuditLogMapper mapper = mock(AuditLogMapper.class);
        AiOrdinaryUsageLimitGuard guard = new AiOrdinaryUsageLimitGuard(config(0, 0, 0), mapper, CLOCK);
        guard.checkAndReserve("tenant-a", 1L, "user", "CHAT", 100, 100).close();
        verify(mapper, never()).selectOrdinaryAiExternalSendForLimits(any(), any(), any(), any(), any());
    }

    @Test
    void 用途別出力上限は共通上限と小さい方を使う() {
        AiConfig config = new AiConfig();
        assertEquals(2048, config.maxOutputTokensFor(AiGatewayRequest.USE_MATCHING));
        assertEquals(1024, config.maxOutputTokensFor(AiGatewayRequest.USE_CHAT));
        assertEquals(4096, config.maxOutputTokensFor(AiGatewayRequest.USE_INGEST_RESUME));
        config.setMaxTokens(256);
        assertEquals(256, config.maxOutputTokensFor(AiGatewayRequest.USE_MATCHING));
    }

    @Test
    void 正規化で除去される文字を含むtenantでも上限が効く() {
        // 監査uriには tenant@a → tenanta と記録される。生のtenantIdで比べると一致せずfail-openになる。
        AiOrdinaryUsageLimitGuard guard = guard(config(1_000, 0, 0), List.of(
                result("tenanta", TODAY,
                        "outcome=RESPONSE_RECEIVED;reason=SUCCEEDED;bytes=100;inTok=600;outTok=300;thinkTok=-;totTok=900;yen=-;yenState=MEASURED;ms=10")));
        var ex = assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant@a", 1L, "user", "CHAT", 100, 100));
        assertEquals(AiOrdinaryUsageLimitGuard.REASON_TENANT_DAILY, ex.reasonCode());
    }

    @Test
    void 下線を含むtenantはそのまま記録され上限が効く() {
        AiOrdinaryUsageLimitGuard guard = guard(config(1_000, 0, 0), List.of(
                result("tenant_a", TODAY,
                        "outcome=RESPONSE_RECEIVED;reason=SUCCEEDED;bytes=100;inTok=600;outTok=300;thinkTok=-;totTok=900;yen=-;yenState=MEASURED;ms=10")));
        assertThrows(AiOrdinaryUsageLimitGuard.AiUsageLimitExceededException.class,
                () -> guard.checkAndReserve("tenant_a", 1L, "user", "CHAT", 100, 100));
    }

    @Test
    void 集計クエリはtenantと利用者で絞り不要な枝を読まない() {
        AuditLogMapper mapper = mock(AuditLogMapper.class);
        when(mapper.selectOrdinaryAiExternalSendForLimits(any(), any(), any(), any(), any()))
                .thenReturn(List.of());
        // 日次tenant上限のみ: RESULTは当日分だけ、ATTEMPT枝はnull
        new AiOrdinaryUsageLimitGuard(config(1_000, 0, 0), mapper, CLOCK)
                .checkAndReserve("tenant@a", 1L, "user", "CHAT", 10, 10).close();
        ArgumentCaptor<java.time.LocalDateTime> resultSince = ArgumentCaptor.forClass(java.time.LocalDateTime.class);
        ArgumentCaptor<String> fragment = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<java.time.LocalDateTime> attemptSince = ArgumentCaptor.forClass(java.time.LocalDateTime.class);
        verify(mapper).selectOrdinaryAiExternalSendForLimits(
                resultSince.capture(), fragment.capture(), attemptSince.capture(), any(), any());
        assertEquals(java.time.LocalDateTime.of(2026, 3, 15, 0, 0), resultSince.getValue());
        assertEquals("&tenant=tenanta&", fragment.getValue());
        assertEquals(null, attemptSince.getValue());
    }
}
