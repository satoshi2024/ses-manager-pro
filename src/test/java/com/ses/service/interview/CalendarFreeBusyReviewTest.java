package com.ses.service.interview;

import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import com.ses.controller.api.CalendarOAuthController;
import com.ses.entity.UserCalendarConnection;
import com.ses.mapper.CalendarSyncJobMapper;
import com.ses.mapper.CustomerContactMapper;
import com.ses.mapper.CustomerMapper;
import com.ses.mapper.EngineerAccountLinkMapper;
import com.ses.mapper.InterviewParticipantMapper;
import com.ses.mapper.InterviewScheduleMapper;
import com.ses.mapper.ProjectMapper;
import com.ses.mapper.ProposalMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserCalendarConnectionMapper;
import com.ses.mapper.UserCalendarSubscriptionMapper;
import com.ses.service.AuditLogService;
import com.ses.service.NotificationService;
import com.ses.service.accounting.AccountingTenantContextHolder;
import com.ses.service.integration.CalendarProviderAdapter;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.web.servlet.view.RedirectView;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * PR #1424再レビュー（カレンダー）の回帰:
 * 中1 空き時間確認は専用executor・全体期限・取消、token更新は列限定＋読んだ時の状態条件。
 * 低4 OAuthのerrorはaccess_deniedだけ「許可しなかった」、他は外部の失敗。
 */
class CalendarFreeBusyReviewTest {

    private static final String KEY = "test-encryption-key-for-calendar-review";
    private static final LocalDateTime NOW = LocalDateTime.of(2027, 1, 15, 10, 0);

    /** 空き時間とrefreshの挙動を差し替えられる模擬adapter。 */
    private static class FakeAdapter implements CalendarProviderAdapter {
        private java.util.function.Function<String, List<BusyInterval>> freeBusyHandler =
                token -> List.of();
        private TokenSet refreshed = new TokenSet("at2", "rt2", 3600L, "");

        public String provider() {
            return "GOOGLE";
        }

        public boolean configured() {
            return true;
        }

        public String authorizationUrl(String state, String codeChallenge) {
            return "";
        }

        public TokenSet exchangeCode(String code, String codeVerifier) {
            return new TokenSet("at", "rt", 3600L, "");
        }

        public TokenSet refresh(String refreshToken) {
            return refreshed;
        }

        public String createCalendar(String accessToken) {
            return "cal-1";
        }

        public String createEvent(String accessToken, String calendarId, CalendarEvent event) {
            return "evt-1";
        }

        public void updateEvent(String accessToken, String calendarId, String externalEventId,
                                CalendarEvent event) {
        }

        public void cancelEvent(String accessToken, String calendarId, String externalEventId) {
        }

        public List<BusyInterval> freeBusy(String accessToken, LocalDateTime from, LocalDateTime to) {
            return freeBusyHandler.apply(accessToken);
        }

        public void revoke(String token) {
        }
    }

    private UserCalendarConnectionMapper connectionMapper;
    private CalendarConnectionServiceImpl service;

    private CalendarConnectionServiceImpl newService(FakeAdapter adapter,
                                                     List<UserCalendarConnection> connections) {
        connectionMapper = mock(UserCalendarConnectionMapper.class);
        when(connectionMapper.selectList(any())).thenReturn(connections);
        service = new CalendarConnectionServiceImpl(
                mock(UserCalendarSubscriptionMapper.class), connectionMapper,
                mock(CalendarSyncJobMapper.class), mock(InterviewScheduleMapper.class),
                mock(InterviewParticipantMapper.class), mock(SysUserMapper.class),
                mock(EngineerAccountLinkMapper.class), mock(CustomerContactMapper.class),
                mock(CustomerMapper.class), mock(ProposalMapper.class), mock(ProjectMapper.class),
                mock(NotificationService.class), mock(IcsGenerator.class), List.of(adapter),
                Clock.fixed(Instant.parse("2027-01-15T01:00:00Z"), ZoneId.of("Asia/Tokyo")),
                KEY, "");
        return service;
    }

    private UserCalendarConnection connection(long id, long userId, LocalDateTime expiresAt)
            throws Exception {
        UserCalendarConnection conn = new UserCalendarConnection();
        conn.setId(id);
        conn.setTenantId("default");
        conn.setUserId(userId);
        conn.setProvider("GOOGLE");
        conn.setStatus("CONNECTED");
        conn.setExternalCalendarId("cal-1");
        conn.setExpiresAt(expiresAt);
        conn.setEncryptedTokens(encryptTokens());
        return conn;
    }

    @Test
    void 空き時間は全体期限で打ち切り遅い接続を積み重ねず取り消す() throws Exception {
        // 中1: 遅い接続が2件あっても待ちは全体期限（ここでは300ms）で終わり、
        // 時間切れの処理は割込みで取り消される（裏で動き続けない）。
        FakeAdapter adapter = new FakeAdapter();
        CountDownLatch started = new CountDownLatch(2);
        AtomicInteger interrupted = new AtomicInteger();
        adapter.freeBusyHandler = token -> {
            started.countDown();
            try {
                // 期限で取り消されるまで戻らない。
                new CountDownLatch(1).await(30, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                interrupted.incrementAndGet();
                Thread.currentThread().interrupt();
                throw new IllegalStateException("cancelled", e);
            }
            return List.of();
        };
        CalendarConnectionServiceImpl svc = newService(adapter,
                List.of(connection(3L, 9L, null), connection(4L, 10L, null)));
        svc.freeBusyDeadlineMillis = 300L;
        try {
            long startNanos = System.nanoTime();
            CalendarConnectionService.FreeBusyResult result = AccountingTenantContextHolder
                    .runWithTenant("default", () -> svc.freeBusy(List.of(9L, 10L),
                            NOW, NOW.plusHours(1)));
            long elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            assertTrue(result.unknown(), "期限切れは「確認できない」");
            assertTrue(result.busy().isEmpty());
            // 接続ごとに300msずつ待てば600ms以上かかる。全体期限なら大きく下回る。
            assertTrue(elapsedMillis < 550L, "全体期限で終わる: " + elapsedMillis + "ms");
            assertEquals(0L, started.getCount(), "2件とも並行して始まる");
            // 取消の割込みが両方へ届くまで少し待つ。
            long waitDeadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (interrupted.get() < 2 && System.nanoTime() < waitDeadline) {
                Thread.sleep(10L);
            }
            assertEquals(2, interrupted.get(), "時間切れの処理は取り消される");
        } finally {
            svc.shutdownFreeBusyExecutor();
        }
    }

    @Test
    void token更新は列限定で読んだ時の状態を条件にする() throws Exception {
        // 中1: refresh後の書込みはencrypted_tokens・expires_at（とupdated_at）だけを、
        // 読んだ時のstatus・暗号文・期限を条件にして書く。行全体のupdateByIdは使わない
        // （その間に解除・つなぎ直しが入っても古い内容で上書きしない）。
        FakeAdapter adapter = new FakeAdapter();
        LocalDateTime readExpiresAt = NOW.minusMinutes(5);
        UserCalendarConnection conn = connection(3L, 9L, readExpiresAt);
        String readEncryptedTokens = conn.getEncryptedTokens();
        CalendarConnectionServiceImpl svc = newService(adapter, List.of(conn));
        try {
            CalendarConnectionService.FreeBusyResult result = AccountingTenantContextHolder
                    .runWithTenant("default", () -> svc.freeBusy(List.of(9L),
                            NOW, NOW.plusHours(1)));
            assertFalse(result.unknown());
            ArgumentCaptor<UpdateWrapper<UserCalendarConnection>> captor =
                    ArgumentCaptor.captor();
            verify(connectionMapper).update(isNull(), captor.capture());
            verify(connectionMapper, never()).updateById(any(UserCalendarConnection.class));
            UpdateWrapper<UserCalendarConnection> update = captor.getValue();
            String sqlSet = update.getSqlSet();
            assertTrue(sqlSet.contains("encrypted_tokens"), sqlSet);
            assertTrue(sqlSet.contains("expires_at"), sqlSet);
            assertFalse(sqlSet.contains("status"), sqlSet);
            assertFalse(sqlSet.contains("external_calendar_id"), sqlSet);
            assertFalse(sqlSet.contains("last_error_kind"), sqlSet);
            assertFalse(sqlSet.contains("granted_scopes"), sqlSet);
            String segment = update.getSqlSegment();
            assertTrue(segment.contains("status"), segment);
            assertTrue(segment.contains("encrypted_tokens"), segment);
            assertTrue(segment.contains("expires_at"), segment);
            // 条件の値に読んだ時の状態が入る。
            assertTrue(update.getParamNameValuePairs().containsValue(readEncryptedTokens),
                    update.getParamNameValuePairs().toString());
            assertTrue(update.getParamNameValuePairs().containsValue("CONNECTED"),
                    update.getParamNameValuePairs().toString());
            assertTrue(update.getParamNameValuePairs().containsValue(readExpiresAt),
                    update.getParamNameValuePairs().toString());
        } finally {
            svc.shutdownFreeBusyExecutor();
        }
    }

    @Test
    void oauthのerrorはaccess_deniedだけ許可しなかった扱いになる() {
        // 低4: server_error等を「許可しなかった」と表示しない。
        CalendarOAuthController controller = new CalendarOAuthController(
                mock(CalendarConnectionService.class), mock(AuditLogService.class));
        RedirectView denied = controller.callback("google", null, null, "access_denied",
                new MockHttpSession(), new MockHttpServletResponse());
        assertEquals("/profile/calendar?error=denied", denied.getUrl());
        RedirectView serverError = controller.callback("google", null, null, "server_error",
                new MockHttpSession(), new MockHttpServletResponse());
        assertEquals("/profile/calendar?error=provider", serverError.getUrl());
        RedirectView other = controller.callback("microsoft", null, null, "temporarily_unavailable",
                new MockHttpSession(), new MockHttpServletResponse());
        assertEquals("/profile/calendar?error=provider", other.getUrl());
    }

    /** serviceの復号と同じ形（AES-GCM、iv前置）でtokenを作る。 */
    private String encryptTokens() throws Exception {
        String json = "{\"accessToken\":\"at\",\"refreshToken\":\"rt\"}";
        byte[] keyBytes = Arrays.copyOf(KEY.getBytes(StandardCharsets.UTF_8), 32);
        byte[] iv = new byte[12];
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(keyBytes, "AES"),
                new GCMParameterSpec(128, iv));
        byte[] cipherText = cipher.doFinal(json.getBytes(StandardCharsets.UTF_8));
        byte[] combined = new byte[iv.length + cipherText.length];
        System.arraycopy(iv, 0, combined, 0, iv.length);
        System.arraycopy(cipherText, 0, combined, iv.length, cipherText.length);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(combined);
    }
}
