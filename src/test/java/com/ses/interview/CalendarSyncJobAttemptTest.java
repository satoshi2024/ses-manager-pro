package com.ses.interview;

import com.ses.entity.CalendarSyncJob;
import com.ses.entity.InterviewSchedule;
import com.ses.entity.UserCalendarConnection;
import com.ses.mapper.CalendarSyncJobMapper;
import com.ses.mapper.InterviewParticipantMapper;
import com.ses.mapper.InterviewScheduleMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.mapper.UserCalendarConnectionMapper;
import com.ses.mapper.UserCalendarSubscriptionMapper;
import com.ses.service.NotificationService;
import com.ses.service.integration.CalendarProviderAdapter;
import com.ses.service.interview.CalendarConnectionServiceImpl;
import com.ses.service.interview.IcsGenerator;
import org.junit.jupiter.api.Test;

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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 同期jobの失敗回数（中15）: 成功では増えず0に戻り、連続失敗だけが上限8へ数えられる。
 * 更新を重ねた予定（attemptCountが大きい状態）でも、成功を挟めば1回の失敗で止まらない。
 */
class CalendarSyncJobAttemptTest {

    private static final String KEY = "test-encryption-key-for-calendar-sync";
    private static final LocalDateTime NOW = LocalDateTime.of(2027, 1, 15, 10, 0);

    /** 成功・失敗を切り替えられる模擬adapter。 */
    private static class FakeAdapter implements CalendarProviderAdapter {
        private final RuntimeException failure;

        FakeAdapter(RuntimeException failure) {
            this.failure = failure;
        }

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
            return new TokenSet("at", "rt", 3600L, "");
        }

        public String createCalendar(String accessToken) {
            return "cal-1";
        }

        public String createEvent(String accessToken, String calendarId, CalendarEvent event) {
            if (failure != null) {
                throw failure;
            }
            return "evt-1";
        }

        public void updateEvent(String accessToken, String calendarId, String externalEventId,
                                CalendarEvent event) {
            if (failure != null) {
                throw failure;
            }
        }

        public void cancelEvent(String accessToken, String calendarId, String externalEventId) {
            if (failure != null) {
                throw failure;
            }
        }

        public List<BusyInterval> freeBusy(String accessToken, LocalDateTime from, LocalDateTime to) {
            return List.of();
        }

        public void revoke(String token) {
        }
    }

    private CalendarSyncJob runJob(CalendarProviderAdapter adapter, int attemptCount) throws Exception {
        CalendarSyncJobMapper syncJobMapper = mock(CalendarSyncJobMapper.class);
        InterviewScheduleMapper scheduleMapper = mock(InterviewScheduleMapper.class);
        UserCalendarConnectionMapper connectionMapper = mock(UserCalendarConnectionMapper.class);

        CalendarSyncJob job = new CalendarSyncJob();
        job.setId(1L);
        job.setTenantId("default");
        job.setScheduleId(2L);
        job.setConnectionId(3L);
        job.setAction("UPSERT");
        job.setCalendarSequence(5);
        job.setExternalEventId("evt-1");
        job.setStatus("PENDING");
        job.setAttemptCount(attemptCount);
        job.setNextAttemptAt(NOW.minusMinutes(1));

        InterviewSchedule schedule = new InterviewSchedule();
        schedule.setId(2L);
        schedule.setTenantId("default");
        schedule.setKind("CLIENT_MEETING");
        schedule.setStatus("CONFIRMED");
        schedule.setCalendarUid("uid-1");
        schedule.setCalendarSequence(5);
        schedule.setStartAt(NOW.plusDays(1));
        schedule.setEndAt(NOW.plusDays(1).plusHours(1));

        UserCalendarConnection conn = new UserCalendarConnection();
        conn.setId(3L);
        conn.setTenantId("default");
        conn.setUserId(9L);
        conn.setProvider("GOOGLE");
        conn.setStatus("CONNECTED");
        conn.setExternalCalendarId("cal-1");
        conn.setEncryptedTokens(encryptTokens());

        when(syncJobMapper.selectList(any())).thenReturn(List.of(job));
        when(scheduleMapper.selectById(2L)).thenReturn(schedule);
        when(connectionMapper.selectById(3L)).thenReturn(conn);

        CalendarConnectionServiceImpl service = new CalendarConnectionServiceImpl(
                mock(UserCalendarSubscriptionMapper.class), connectionMapper, syncJobMapper,
                scheduleMapper, mock(InterviewParticipantMapper.class), mock(SysUserMapper.class),
                mock(NotificationService.class), mock(IcsGenerator.class), List.of(adapter),
                Clock.fixed(Instant.parse("2027-01-15T01:00:00Z"), ZoneId.of("Asia/Tokyo")),
                KEY, "");
        assertEquals(1, service.processSyncJobs(NOW));
        return job;
    }

    @Test
    void 成功すると失敗回数は0に戻る() throws Exception {
        CalendarSyncJob job = runJob(new FakeAdapter(null), 7);
        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals(0, job.getAttemptCount());
    }

    @Test
    void 失敗だけが数えられ上限で止まる() throws Exception {
        CalendarProviderAdapter.CalendarProviderException failure =
                new CalendarProviderAdapter.CalendarProviderException("HTTP_500", false);
        CalendarSyncJob first = runJob(new FakeAdapter(failure), 0);
        assertEquals("PENDING", first.getStatus());
        assertEquals(1, first.getAttemptCount());

        CalendarSyncJob eighth = runJob(new FakeAdapter(failure), 7);
        assertEquals("DEAD", eighth.getStatus());
        assertEquals(8, eighth.getAttemptCount());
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
