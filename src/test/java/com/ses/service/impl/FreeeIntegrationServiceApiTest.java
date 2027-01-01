package com.ses.service.impl;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ses.common.exception.BusinessException;
import com.ses.entity.FreeeConnection;
import com.ses.mapper.FreeeConnectionMapper;
import com.ses.mapper.FreeeEmployeeLinkMapper;
import com.ses.mapper.EngineerMapper;
import com.ses.service.FreeeIntegrationService;
import com.ses.test.ProductionHttpMessageConverters;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.lang.reflect.Method;
import java.time.LocalDateTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.ExpectedCount.twice;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * S11 T072: OAuth/refresh共通基盤（apiGet/apiPost）のHTTP error matrix。
 *
 * <ul>
 *   <li>401はrefreshを1回だけ実行して再試行（無限refreshしない）</li>
 *   <li>429はexponential backoff後に再試行し、上限で失敗</li>
 *   <li>timeout/5xxは503 BusinessException</li>
 *   <li>4xx validationはretryしない</li>
 *   <li>冪等キーと相関IDがヘッダーへ付与される</li>
 *   <li>秘密情報（token）がログへ出力されない</li>
 * </ul>
 */
class FreeeIntegrationServiceApiTest {

    private FreeeConnectionMapper connectionMapper;
    private RestTemplate restTemplate;
    private MockRestServiceServer server;
    private FreeeIntegrationServiceImpl service;
    private FreeeConnection connection;

    @BeforeEach
    void setUp() throws Exception {
        connectionMapper = mock(FreeeConnectionMapper.class);
        FreeeEmployeeLinkMapper linkMapper = mock(FreeeEmployeeLinkMapper.class);
        EngineerMapper engineerMapper = mock(EngineerMapper.class);
        restTemplate = ProductionHttpMessageConverters.restTemplate();
        server = MockRestServiceServer.bindTo(restTemplate).build();
        ApplicationContext applicationContext = mock(ApplicationContext.class);
        service = new FreeeIntegrationServiceImpl(connectionMapper, linkMapper, engineerMapper,
                restTemplate, applicationContext);
        ReflectionTestUtils.setField(service, "apiBase", "https://api.freee.co.jp");
        ReflectionTestUtils.setField(service, "oauthBase", "https://accounts.secure.freee.co.jp/public_api");
        ReflectionTestUtils.setField(service, "encryptionKey", "change-me-change-me-change-me-1234");
        ReflectionTestUtils.setField(service, "activeProfile", "test");
        // 429のbackoffで実sleepしない
        ReflectionTestUtils.setField(service, "sleeper",
                (FreeeIntegrationServiceImpl.Sleeper) millis -> { });
        when(applicationContext.getBean(FreeeIntegrationService.class)).thenReturn(service);

        connection = new FreeeConnection();
        connection.setId(1L);
        connection.setAccessTokenEncrypted(encrypt(service, "access-token-1"));
        connection.setRefreshTokenEncrypted(encrypt(service, "refresh-token-1"));
        connection.setTokenExpiresAt(LocalDateTime.now().plusHours(1));
        when(connectionMapper.selectOne(any())).thenReturn(connection);
        when(connectionMapper.selectLatestForUpdate()).thenReturn(connection);
        // #1717: リース獲得・確定CASは成功させる
        when(connectionMapper.claimRefreshLeaseCas(any(), anyInt(), any(), any(), any())).thenReturn(1);
        when(connectionMapper.commitRefreshTokenCas(any(), anyInt(), any(), any(), any(), any(), any()))
                .thenReturn(1);
    }

    private String encrypt(FreeeIntegrationServiceImpl svc, String plain) throws Exception {
        Method m = FreeeIntegrationServiceImpl.class.getDeclaredMethod("encrypt", String.class);
        m.setAccessible(true);
        return (String) m.invoke(svc, plain);
    }

    @Test
    void apiGetは401でrefreshを1回だけ実行して再試行する() throws Exception {
        // 1回目: 401。refresh後の2回目: 200
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer access-token-1"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.UNAUTHORIZED));
        server.expect(once(), requestTo("https://accounts.secure.freee.co.jp/public_api/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("{\"access_token\":\"access-token-2\",\"refresh_token\":\"refresh-token-2\",\"expires_in\":3600}",
                        MediaType.APPLICATION_JSON));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("Authorization", "Bearer access-token-2"))
                .andRespond(withSuccess("{\"records\":[]}", MediaType.APPLICATION_JSON));

        var body = service.apiGet("/hr/api/v1/attendance/updated");
        server.verify();
        assertTrue(body.has("records"));
    }

    @Test
    void apiGetは429をbackoff後に再試行して成功する() {
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withSuccess("{\"records\":[]}", MediaType.APPLICATION_JSON));

        var body = service.apiGet("/hr/api/v1/attendance/updated");
        server.verify();
        assertTrue(body.has("records"));
    }

    @Test
    void apiGetはtimeoutを503へ変換する() {
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(request -> {
                    throw new org.springframework.web.client.ResourceAccessException("Read timed out");
                });
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(503, ex.getCode());
    }

    @Test
    void apiGetは4xxValidationをretryせず400へ変換する() {
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.BAD_REQUEST));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(400, ex.getCode());
        server.verify(); // 再試行されない（リクエスト1回のみ）
    }

    @Test
    void apiGetは未接続ならnotConnected() {
        when(connectionMapper.selectOne(any())).thenReturn(null);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals("error.payroll.notConnected", ex.getMessage());
    }

    @Test
    void apiPostは冪等キーと相関IDをヘッダーへ付与する() {
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/monthly"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("Idempotency-Key", "att-sync-abc"))
                .andExpect(header("X-Correlation-ID", "corr-xyz"))
                .andExpect(header("Authorization", "Bearer access-token-1"))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        service.apiPost("/hr/api/v1/attendance/monthly",
                java.util.Map.of("engineerId", 1), "att-sync-abc", "corr-xyz");
        server.verify();
    }

    @Test
    void apiGetは秘密情報をログへ出力しない() throws Exception {
        // 429でbackoffログが出る経路で、token文字列がログに載らないことを確認する
        server.expect(twice(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS));

        ch.qos.logback.classic.Logger logger =
                (ch.qos.logback.classic.Logger) org.slf4j.LoggerFactory.getLogger(FreeeIntegrationServiceImpl.class);
        ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent> appender =
                new ch.qos.logback.core.read.ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThrows(BusinessException.class, () -> service.apiGet("/hr/api/v1/attendance/updated"));
        } finally {
            logger.detachAppender(appender);
        }
        boolean leaked = appender.list.stream()
                .flatMap(e -> java.util.Arrays.stream(e.getFormattedMessage().split("\\s+")))
                .anyMatch(w -> w.contains("access-token-1") || w.contains("refresh-token-1"));
        assertTrue(!leaked, "秘密情報（access/refresh token）がログへ出力されました: " + appender.list);
    }

    @Test
    void freee無効時は有効なtokenが残っていても通信しない_1183() {
        ReflectionTestUtils.setField(service, "enabled", false);
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals("error.payroll.freeeDisabled", ex.getMessage());
        assertThrows(BusinessException.class,
                () -> service.hrApiPut("/hr/api/v1/work_record_summaries/1", java.util.Map.of(), "corr-1183"));
        server.verify(); // freeeへのリクエストは1件も無い
    }

    @Test
    void apiGetの403は初めてなら利用制限の可能性として送信を止め_待った後も403なら権限誤り_1711() {
        // 初めての403: 権限誤りと決めつけず、利用制限の可能性として送信を止める
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"error\":\"access_denied\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException first = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(429, first.getCode());
        assertEquals("error.payroll.rateLimitSuspected", first.getMessage());
        assertEquals(600, first.getRetryAfterSeconds(), "403抑制の残り秒数を例外に載せる");
        verify(connectionMapper).suspendSending(any(), org.mockito.ArgumentMatchers.eq("FORBIDDEN_SUSPECT"),
                any(), any());

        // 約10分待った後の試行でも403: 権限誤りとして失敗する
        server.verify();
        server.reset();
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT");
        connection.setSendSuspendedUntil(LocalDateTime.now().minusMinutes(1));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"error\":\"access_denied\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException second = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(403, second.getCode());
        assertEquals("error.payroll.permissionDenied", second.getMessage());
        server.verify();
    }

    @Test
    void 送信抑制中はfreeeへ送らない_1711() {
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT");
        connection.setSendSuspendedUntil(LocalDateTime.now().plusMinutes(5));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals("error.payroll.rateLimitSuspected", ex.getMessage());
        assertTrue(ex.getRetryAfterSeconds() != null
                        && ex.getRetryAfterSeconds() > 240 && ex.getRetryAfterSeconds() <= 300,
                "抑制が解けるまでの残り秒数を載せる: " + ex.getRetryAfterSeconds());
        server.verify(); // freeeへのリクエストは1件も無い
    }

    @Test
    void RetryAfterが内部待機上限より長い429は再試行せず送信を止めて秒数を載せる() {
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS)
                        .header("Retry-After", "120"));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(429, ex.getCode());
        assertEquals("error.payroll.rateLimited", ex.getMessage());
        assertEquals(120, ex.getRetryAfterSeconds(), "Retry-Afterの秒数を例外に載せる");
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("RATE_LIMITED"), any(), any());
        server.verify(); // 指示より早く再試行しない（リクエスト1回のみ）
    }

    @Test
    void 送信403の後の取得成功では印が消えず_待機明けの送信403で権限誤りと確定する_1711() {
        ReflectionTestUtils.setField(service, "hrApiBase", "https://api.freee.co.jp/hr");
        String summaryPath = "/api/v1/employees/1/work_record_summaries/2026/8";
        // 1回目の送信（PUT）403: 書き込みの印を付けて約10分待つ
        server.expect(once(), requestTo("https://api.freee.co.jp/hr" + summaryPath))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"error\":\"access_denied\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException first = assertThrows(BusinessException.class,
                () -> service.hrApiPut(summaryPath, java.util.Map.of(), "corr-write-403"));
        assertEquals(429, first.getCode());
        assertEquals("error.payroll.rateLimitSuspected", first.getMessage());
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_SUSPECT_WRITE"), any(), any());

        // 待機明け: 送信前のGETは成功する（読み取り権限はある）が、書き込みの印は消えない
        server.verify();
        server.reset();
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT_WRITE");
        connection.setSendSuspendedUntil(LocalDateTime.now().minusMinutes(1));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr" + summaryPath))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));
        service.hrApiGet(summaryPath, null);
        server.verify();
        verify(connectionMapper, never()).clearSendSuspension(any(), any());
        verify(connectionMapper, never()).clearReadSendSuspension(any(), any());
        assertEquals("FORBIDDEN_SUSPECT_WRITE", connection.getSendSuspensionKind(),
                "読み取りの成功で書き込みの403の印を消さない");

        // 続く送信（PUT）がまた403: 「初めての403」ではなく権限誤りと確定する
        server.reset();
        server.expect(once(), requestTo("https://api.freee.co.jp/hr" + summaryPath))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"error\":\"access_denied\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException second = assertThrows(BusinessException.class,
                () -> service.hrApiPut(summaryPath, java.util.Map.of(), "corr-write-403-2"));
        assertEquals(403, second.getCode());
        assertEquals("error.payroll.permissionDenied", second.getMessage());
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_CONFIRMED_WRITE"), any(), any());
        server.verify();
    }

    @Test
    void 読み取り403の印は取得成功で消え_1時間を超えた印は初回として扱い直す_1711() {
        // 読み取りの印は読み取りの成功で消える
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT");
        connection.setSendSuspendedUntil(LocalDateTime.now().minusMinutes(1));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withSuccess("{\"records\":[]}", MediaType.APPLICATION_JSON));
        service.apiGet("/hr/api/v1/attendance/updated");
        server.verify();
        verify(connectionMapper).clearReadSendSuspension(any(), any());

        // 印を付けてから1時間超（抑制期限から50分超）の403は、権限確定にせず初回として待つ
        server.reset();
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT_WRITE");
        connection.setSendSuspendedUntil(LocalDateTime.now().minusMinutes(51));
        ReflectionTestUtils.setField(service, "hrApiBase", "https://api.freee.co.jp/hr");
        String summaryPath = "/api/v1/employees/1/work_record_summaries/2026/8";
        server.expect(once(), requestTo("https://api.freee.co.jp/hr" + summaryPath))
                .andExpect(method(HttpMethod.PUT))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"error\":\"access_denied\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException stale = assertThrows(BusinessException.class,
                () -> service.hrApiPut(summaryPath, java.util.Map.of(), "corr-stale-403"));
        assertEquals(429, stale.getCode(), "古い印と結び付けて権限誤りと確定しない");
        assertEquals(600, stale.getRetryAfterSeconds());
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_SUSPECT_WRITE"), any(), any());
        server.verify();
    }

    @Test
    void 読み取り403で権限確定した後に取得成功で印が消え_次の403は初回として待つ_1711() {
        // 待機明けの読み取り403で権限不足と確定する（読み取りの確定印）
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT");
        connection.setSendSuspendedUntil(LocalDateTime.now().minusMinutes(1));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"error\":\"access_denied\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException confirmed = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(403, confirmed.getCode());
        assertEquals("error.payroll.permissionDenied", confirmed.getMessage());
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_CONFIRMED"), any(), any());

        // freee側で権限を直してGETが成功したら、読み取りの確定印は消える
        server.verify();
        server.reset();
        connection.setSendSuspensionKind("FORBIDDEN_CONFIRMED");
        connection.setSendSuspendedUntil(null);
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withSuccess("{\"records\":[]}", MediaType.APPLICATION_JSON));
        service.apiGet("/hr/api/v1/attendance/updated");
        server.verify();
        verify(connectionMapper).clearReadSendSuspension(any(), any());
        assertEquals(null, connection.getSendSuspensionKind(),
                "読み取りの権限確定の印はGET成功で消える");

        // 後日の一時的な403は権限不足と即断せず、初回として約10分待つ
        server.reset();
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"error\":\"access_denied\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException firstAgain = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(429, firstAgain.getCode(), "印が消えた後の403は初回として待つ");
        assertEquals("error.payroll.rateLimitSuspected", firstAgain.getMessage());
        assertEquals(600, firstAgain.getRetryAfterSeconds());
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_SUSPECT"), any(), any());
        server.verify();
    }

    @Test
    void 書き込み403で権限確定した印は取得成功で消えない_1711() {
        connection.setSendSuspensionKind("FORBIDDEN_CONFIRMED_WRITE");
        connection.setSendSuspendedUntil(null);
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withSuccess("{\"records\":[]}", MediaType.APPLICATION_JSON));
        service.apiGet("/hr/api/v1/attendance/updated");
        server.verify();
        verify(connectionMapper, never()).clearSendSuspension(any(), any());
        verify(connectionMapper, never()).clearReadSendSuspension(any(), any());
        assertEquals("FORBIDDEN_CONFIRMED_WRITE", connection.getSendSuspensionKind(),
                "読み取りの成功で書き込みの権限確定の印を消さない");
    }

    @Test
    void 書き込み403の疑いの印がある接続で読み取り403が確定しても印を落とさない_1711() {
        // 書き込みの疑いの印の待機明けに読み取りが403: 読み取り確定
        // （FORBIDDEN_CONFIRMED、GET成功で消える）へ落とさず、書き込み確定へ寄せる
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT_WRITE");
        connection.setSendSuspendedUntil(LocalDateTime.now().minusMinutes(1));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"error\":\"access_denied\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException confirmed = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(403, confirmed.getCode());
        assertEquals("error.payroll.permissionDenied", confirmed.getMessage());
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_CONFIRMED_WRITE"), any(), any());
        verify(connectionMapper, never()).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_CONFIRMED"), any(), any());
        server.verify();

        // 寄せた書き込み確定の印は、その後のGET成功でも消えない
        server.reset();
        connection.setSendSuspensionKind("FORBIDDEN_CONFIRMED_WRITE");
        connection.setSendSuspendedUntil(null);
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withSuccess("{\"records\":[]}", MediaType.APPLICATION_JSON));
        service.apiGet("/hr/api/v1/attendance/updated");
        server.verify();
        verify(connectionMapper, never()).clearSendSuspension(any(), any());
        verify(connectionMapper, never()).clearReadSendSuspension(any(), any());
        assertEquals("FORBIDDEN_CONFIRMED_WRITE", connection.getSendSuspensionKind(),
                "読み取りの成功で書き込みの権限確定の印を消さない");

        // user_do_not_have_permission による即時確定でも同じく印を落とさない
        server.reset();
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT_WRITE");
        connection.setSendSuspendedUntil(LocalDateTime.now().minusMinutes(1));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(org.springframework.http.HttpStatus.FORBIDDEN)
                        .body("{\"code\":\"user_do_not_have_permission\"}")
                        .contentType(MediaType.APPLICATION_JSON));
        BusinessException confirmedByCode = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(403, confirmedByCode.getCode());
        assertEquals("error.payroll.permissionDenied", confirmedByCode.getMessage());
        verify(connectionMapper, times(2)).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_CONFIRMED_WRITE"), any(), any());
        verify(connectionMapper, never()).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_CONFIRMED"), any(), any());
        server.verify();
    }

    @Test
    void 書き込み403の印は429で上書きされず期限だけ延びる_1711() {
        connection.setSendSuspensionKind("FORBIDDEN_SUSPECT_WRITE");
        connection.setSendSuspendedUntil(LocalDateTime.now().minusMinutes(1));
        server.expect(once(), requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS)
                        .header("Retry-After", "120"));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(429, ex.getCode());
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("FORBIDDEN_SUSPECT_WRITE"), any(), any());
        verify(connectionMapper, never()).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("RATE_LIMITED"), any(), any());
        server.verify();
    }

    @Test
    void 再試行を使い切った429は送信を止めて待つ秒数を載せる() {
        server.expect(org.springframework.test.web.client.ExpectedCount.times(3),
                        requestTo("https://api.freee.co.jp/hr/api/v1/attendance/updated"))
                .andRespond(withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS));
        BusinessException ex = assertThrows(BusinessException.class,
                () -> service.apiGet("/hr/api/v1/attendance/updated"));
        assertEquals(429, ex.getCode());
        assertEquals("error.payroll.rateLimited", ex.getMessage());
        assertEquals(30, ex.getRetryAfterSeconds(), "Retry-Afterが無ければ既定の待機秒数を載せる");
        verify(connectionMapper).suspendSending(any(),
                org.mockito.ArgumentMatchers.eq("RATE_LIMITED"), any(), any());
        server.verify();
    }
}
