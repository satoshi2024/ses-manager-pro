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
import static org.junit.jupiter.api.Assertions.assertTrue;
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
        private RuntimeException updateFailure;
        private int createCount;
        private int updateCount;
        private int cancelCount;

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
            createCount++;
            if (failure != null) {
                throw failure;
            }
            return "evt-1";
        }

        public void updateEvent(String accessToken, String calendarId, String externalEventId,
                                CalendarEvent event) {
            updateCount++;
            if (updateFailure != null) {
                throw updateFailure;
            }
            if (failure != null) {
                throw failure;
            }
        }

        public void cancelEvent(String accessToken, String calendarId, String externalEventId) {
            cancelCount++;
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

    private FakeAdapter lastAdapter;
    private NotificationService lastNotificationService;
    private UserCalendarConnectionMapper lastConnectionMapper;
    private String connCalendarId = "cal-1";
    private LocalDateTime connUpdatedAt;
    private boolean removedRecipient;
    private String jobAction = "UPSERT";

    private CalendarSyncJob runJob(CalendarProviderAdapter adapter, int attemptCount) throws Exception {
        if (adapter instanceof FakeAdapter fake) lastAdapter = fake;
        CalendarSyncJobMapper syncJobMapper = mock(CalendarSyncJobMapper.class);
        InterviewScheduleMapper scheduleMapper = mock(InterviewScheduleMapper.class);
        UserCalendarConnectionMapper connectionMapper = mock(UserCalendarConnectionMapper.class);

        CalendarSyncJob job = new CalendarSyncJob();
        job.setId(1L);
        job.setTenantId("default");
        job.setScheduleId(2L);
        job.setConnectionId(3L);
        job.setAction(jobAction);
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
        // 接続の持ち主（user 9）が担当者。外れた相手の検証では担当者を別にする。
        schedule.setOrganizerUserId(removedRecipient ? 1L : 9L);
        schedule.setStartAt(NOW.plusDays(1));
        schedule.setEndAt(NOW.plusDays(1).plusHours(1));

        UserCalendarConnection conn = new UserCalendarConnection();
        conn.setId(3L);
        conn.setTenantId("default");
        conn.setUserId(9L);
        conn.setProvider("GOOGLE");
        conn.setStatus("CONNECTED");
        conn.setExternalCalendarId(connCalendarId);
        conn.setUpdatedAt(connUpdatedAt);
        conn.setEncryptedTokens(encryptTokens());
        lastConnectionMapper = connectionMapper;

        when(syncJobMapper.selectList(any())).thenReturn(List.of(job));
        when(syncJobMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(scheduleMapper.selectById(2L)).thenReturn(schedule);
        when(connectionMapper.selectById(3L)).thenReturn(conn);

        CalendarConnectionServiceImpl service = new CalendarConnectionServiceImpl(
                mock(UserCalendarSubscriptionMapper.class), connectionMapper, syncJobMapper,
                scheduleMapper, mock(InterviewParticipantMapper.class), mock(SysUserMapper.class),
                mock(com.ses.mapper.EngineerAccountLinkMapper.class),
                mock(com.ses.mapper.CustomerContactMapper.class),
                mock(com.ses.mapper.CustomerMapper.class),
                mock(com.ses.mapper.ProposalMapper.class),
                mock(com.ses.mapper.ProjectMapper.class),
                lastNotificationService = mock(NotificationService.class),
                mock(IcsGenerator.class), List.of(adapter),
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

    @Test
    void 外部予定が無い404の変更は作成し直して成功する() throws Exception {
        // #1420: つなぎ直し後の新しいカレンダーに前の予定番号で変更を送ると404になる。
        FakeAdapter adapter = new FakeAdapter(null);
        adapter.updateFailure =
                new CalendarProviderAdapter.CalendarProviderException("HTTP_404", false);
        CalendarSyncJob job = runJob(adapter, 3);
        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals(1, adapter.createCount, "作成し直す");
        assertEquals(0, job.getAttemptCount());
        assertEquals(null, job.getLastErrorKind(), "成功した行に前の失敗を残さない（#1422）");
    }

    @Test
    void 外部予定が削除済みの410の変更も作成し直して成功する() throws Exception {
        // 低2（#1420）: Googleは削除済みの予定に410を返すことがある。404と同じ扱いにする。
        FakeAdapter adapter = new FakeAdapter(null);
        adapter.updateFailure =
                new CalendarProviderAdapter.CalendarProviderException("HTTP_410", false);
        CalendarSyncJob job = runJob(adapter, 3);
        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals(1, adapter.createCount, "作成し直す");
        assertEquals(0, job.getAttemptCount());
    }

    @Test
    void 外部予定が削除済みの410の取消は済んだものとして成功する() throws Exception {
        // 低2（#1420）: 取消先が410でも失敗として数え続けない。
        jobAction = "CANCEL";
        FakeAdapter adapter = new FakeAdapter(
                new CalendarProviderAdapter.CalendarProviderException("HTTP_410", false));
        CalendarSyncJob job = runJob(adapter, 3);
        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals(1, adapter.cancelCount);
        assertEquals(0, adapter.createCount, "作成し直さない");
        assertEquals(0, job.getAttemptCount());
    }

    @Test
    void 成功すると接続側の直近の失敗も消す更新が入る() throws Exception {
        // #1422
        runJob(new FakeAdapter(null), 0);
        org.mockito.Mockito.verify(lastConnectionMapper)
                .update(org.mockito.ArgumentMatchers.isNull(), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void つなぎ直した後に再び許可が切れたら改めて通知する() throws Exception {
        // #1421: 重複防止の鍵が接続の世代で変わる。
        var failure = new CalendarProviderAdapter.CalendarProviderException("HTTP_401", true);
        connCalendarId = "cal-1";
        connUpdatedAt = LocalDateTime.of(2027, 1, 10, 10, 0);
        runJob(new FakeAdapter(failure), 0);
        org.mockito.ArgumentCaptor<String> firstBody =
                org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.ArgumentCaptor<String> firstKey =
                org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(lastNotificationService).publishToUser(
                org.mockito.ArgumentMatchers.eq(9L),
                org.mockito.ArgumentMatchers.eq("CALENDAR_RECONNECT"),
                org.mockito.ArgumentMatchers.any(), firstBody.capture(),
                org.mockito.ArgumentMatchers.any(), firstKey.capture(),
                org.mockito.ArgumentMatchers.any());
        assertTrue(firstBody.getValue().contains("notification.msg.CALENDAR_RECONNECT"),
                firstBody.getValue());

        connCalendarId = "cal-2";
        connUpdatedAt = LocalDateTime.of(2027, 1, 12, 10, 0);
        runJob(new FakeAdapter(failure), 0);
        org.mockito.ArgumentCaptor<String> secondKey =
                org.mockito.ArgumentCaptor.forClass(String.class);
        org.mockito.Mockito.verify(lastNotificationService).publishToUser(
                org.mockito.ArgumentMatchers.eq(9L),
                org.mockito.ArgumentMatchers.eq("CALENDAR_RECONNECT"),
                org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                org.mockito.ArgumentMatchers.any(), secondKey.capture(),
                org.mockito.ArgumentMatchers.any());
        org.junit.jupiter.api.Assertions.assertNotEquals(firstKey.getValue(), secondKey.getValue());
    }

    @Test
    void 参加者から外れた相手の仕事は作成変更でなく取消として処理する() throws Exception {
        // #1425: 積まれた後に外れた相手へ、外部の予定を作り直したり変更したりしない。
        removedRecipient = true;
        FakeAdapter adapter = new FakeAdapter(null);
        CalendarSyncJob job = runJob(adapter, 0);
        assertEquals("CANCEL", job.getAction());
        assertEquals("SUCCEEDED", job.getStatus());
        assertEquals(1, adapter.cancelCount, "外部の予定を取り消す");
        assertEquals(0, adapter.updateCount, "変更は送らない");
        assertEquals(0, adapter.createCount, "作成し直さない");
    }

    /** #1485: 同期job・OAuth接続・解除の外部HTTP通信はDBトランザクションの外で実行する。 */
    @Test
    void 外部カレンダーHTTP通信はDBトランザクションの外で実行される() throws Exception {
        java.util.concurrent.atomic.AtomicBoolean txActive = new java.util.concurrent.atomic.AtomicBoolean(false);
        org.springframework.transaction.PlatformTransactionManager txManager =
                new org.springframework.transaction.PlatformTransactionManager() {
                    @Override
                    public org.springframework.transaction.TransactionStatus getTransaction(
                            org.springframework.transaction.TransactionDefinition definition) {
                        txActive.set(true);
                        return new org.springframework.transaction.support.SimpleTransactionStatus();
                    }

                    @Override
                    public void commit(org.springframework.transaction.TransactionStatus status) {
                        txActive.set(false);
                    }

                    @Override
                    public void rollback(org.springframework.transaction.TransactionStatus status) {
                        txActive.set(false);
                    }
                };
        java.util.List<String> txStates = new java.util.ArrayList<>();
        CalendarProviderAdapter recording = new CalendarProviderAdapter() {
            public String provider() { return "GOOGLE"; }
            public boolean configured() { return true; }
            public String authorizationUrl(String s, String c) { return ""; }
            public TokenSet exchangeCode(String c, String v) {
                txStates.add("exchangeCode:" + txActive.get());
                return new TokenSet("at", "rt", 3600L, "");
            }
            public TokenSet refresh(String rt) {
                txStates.add("refresh:" + txActive.get());
                return new TokenSet("at2", "rt2", 3600L, "");
            }
            public String createCalendar(String at) {
                txStates.add("createCalendar:" + txActive.get());
                return "cal-1";
            }
            public String createEvent(String at, String cal, CalendarEvent e) {
                txStates.add("createEvent:" + txActive.get());
                return "evt-new";
            }
            public void updateEvent(String at, String cal, String id, CalendarEvent e) {
                txStates.add("updateEvent:" + txActive.get());
            }
            public void cancelEvent(String at, String cal, String id) {
                txStates.add("cancelEvent:" + txActive.get());
            }
            public List<BusyInterval> freeBusy(String at, LocalDateTime f, LocalDateTime t) { return List.of(); }
            public void revoke(String t) {
                txStates.add("revoke:" + txActive.get());
            }
        };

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
        job.setAttemptCount(0);
        job.setNextAttemptAt(NOW.minusMinutes(1));
        InterviewSchedule schedule = new InterviewSchedule();
        schedule.setId(2L);
        schedule.setTenantId("default");
        schedule.setKind("CLIENT_MEETING");
        schedule.setStatus("CONFIRMED");
        schedule.setCalendarUid("uid-1");
        schedule.setCalendarSequence(5);
        schedule.setOrganizerUserId(9L);
        schedule.setStartAt(NOW.plusDays(1));
        schedule.setEndAt(NOW.plusDays(1).plusHours(1));
        UserCalendarConnection conn = new UserCalendarConnection();
        conn.setId(3L);
        conn.setTenantId("default");
        conn.setUserId(9L);
        conn.setProvider("GOOGLE");
        conn.setStatus("CONNECTED");
        conn.setExternalCalendarId("cal-1");
        conn.setExpiresAt(NOW.minusMinutes(5));
        conn.setEncryptedTokens(encryptTokens());
        when(syncJobMapper.selectList(any())).thenReturn(List.of(job));
        when(syncJobMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(1);
        when(scheduleMapper.selectById(2L)).thenReturn(schedule);
        when(connectionMapper.selectById(3L)).thenReturn(conn);
        when(connectionMapper.selectOne(any())).thenReturn(conn);

        CalendarConnectionServiceImpl service = new CalendarConnectionServiceImpl(
                mock(UserCalendarSubscriptionMapper.class), connectionMapper, syncJobMapper,
                scheduleMapper, mock(InterviewParticipantMapper.class), mock(SysUserMapper.class),
                mock(com.ses.mapper.EngineerAccountLinkMapper.class),
                mock(com.ses.mapper.CustomerContactMapper.class),
                mock(com.ses.mapper.CustomerMapper.class),
                mock(com.ses.mapper.ProposalMapper.class),
                mock(com.ses.mapper.ProjectMapper.class),
                mock(NotificationService.class),
                mock(IcsGenerator.class), List.of(recording),
                Clock.fixed(Instant.parse("2027-01-15T01:00:00Z"), ZoneId.of("Asia/Tokyo")),
                KEY, "");
        @SuppressWarnings("unchecked")
        org.springframework.beans.factory.ObjectProvider<org.springframework.transaction.PlatformTransactionManager>
                txProvider = mock(org.springframework.beans.factory.ObjectProvider.class);
        when(txProvider.getIfAvailable()).thenReturn(txManager);
        java.lang.reflect.Field field = CalendarConnectionServiceImpl.class
                .getDeclaredField("transactionManagerProvider");
        field.setAccessible(true);
        field.set(service, txProvider);

        assertEquals(1, service.processSyncJobs(NOW));
        assertEquals("SUCCEEDED", job.getStatus());

        com.ses.service.accounting.AccountingTenantContextHolder.runWithTenant("default", () -> {
            service.completeAuthorization("GOOGLE", "code", "verifier");
            service.disconnect("GOOGLE");
        });

        assertEquals(List.of(
                "refresh:false",
                "updateEvent:false",
                "exchangeCode:false",
                "createCalendar:false",
                "revoke:false"), txStates);
    }

    /** PR #1486 第3回レビュー 低1: 通信中に面談が更新された場合は古い結果で上書きしない。 */
    @Test
    void 通信中に面談が更新されたらSUCCEEDEDで上書きせずPENDINGのまま残す() throws Exception {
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
        job.setExternalEventId(null);
        job.setStatus("PENDING");
        job.setAttemptCount(0);
        job.setNextAttemptAt(NOW.minusMinutes(1));

        InterviewSchedule schedule = new InterviewSchedule();
        schedule.setId(2L);
        schedule.setTenantId("default");
        schedule.setKind("CLIENT_MEETING");
        schedule.setStatus("CONFIRMED");
        schedule.setCalendarUid("uid-1");
        schedule.setCalendarSequence(5);
        schedule.setOrganizerUserId(9L);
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
        // 通信中に別処理で calendar_sequence が 6 に進み、条件付き更新が 0 件になった想定。
        when(syncJobMapper.update(org.mockito.ArgumentMatchers.isNull(), any())).thenReturn(0);
        when(scheduleMapper.selectById(2L)).thenReturn(schedule);
        when(connectionMapper.selectById(3L)).thenReturn(conn);

        CalendarConnectionServiceImpl service = new CalendarConnectionServiceImpl(
                mock(UserCalendarSubscriptionMapper.class), connectionMapper, syncJobMapper,
                scheduleMapper, mock(InterviewParticipantMapper.class), mock(SysUserMapper.class),
                mock(com.ses.mapper.EngineerAccountLinkMapper.class),
                mock(com.ses.mapper.CustomerContactMapper.class),
                mock(com.ses.mapper.CustomerMapper.class),
                mock(com.ses.mapper.ProposalMapper.class),
                mock(com.ses.mapper.ProjectMapper.class),
                mock(NotificationService.class),
                mock(IcsGenerator.class), List.of(new FakeAdapter(null)),
                Clock.fixed(Instant.parse("2027-01-15T01:00:00Z"), ZoneId.of("Asia/Tokyo")),
                KEY, "");

        assertEquals(1, service.processSyncJobs(NOW));
        assertEquals("PENDING", job.getStatus(), "古い結果でSUCCEEDEDにしない");
        assertEquals(5, job.getCalendarSequence());

        @SuppressWarnings("unchecked")
        org.mockito.ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper<CalendarSyncJob>>
                captor = org.mockito.ArgumentCaptor.forClass(
                        com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper.class);
        org.mockito.Mockito.verify(syncJobMapper, org.mockito.Mockito.times(2))
                .update(org.mockito.ArgumentMatchers.isNull(), captor.capture());
        var first = captor.getAllValues().get(0);
        assertTrue(first.getSqlSegment().contains("status"), first.getSqlSegment());
        assertTrue(first.getSqlSegment().contains("calendar_sequence"), first.getSqlSegment());
        assertTrue(first.getSqlSegment().contains("action"), first.getSqlSegment());
        assertTrue(first.getParamNameValuePairs().containsValue("PENDING"));
        assertTrue(first.getParamNameValuePairs().containsValue(5));
        assertTrue(first.getParamNameValuePairs().containsValue("UPSERT"));
        // 2回目は新規作成した external_event_id だけを未記録の行に保存する。
        var second = captor.getAllValues().get(1);
        assertTrue(second.getSqlSet().contains("external_event_id"), second.getSqlSet());
        assertTrue(!second.getSqlSet().contains("status"), second.getSqlSet());
        assertTrue(!second.getSqlSet().contains("calendar_sequence"), second.getSqlSet());
        assertTrue(second.getSqlSegment().contains("external_event_id IS NULL"), second.getSqlSegment());
        // 接続側の last_error_kind は消さない。
        org.mockito.Mockito.verify(connectionMapper, org.mockito.Mockito.never())
                .update(org.mockito.ArgumentMatchers.isNull(), any());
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
