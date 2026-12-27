package com.ses.service.security;

import com.ses.backup.quiesce.BackupQuiesceProperties;
import com.ses.backup.quiesce.BackupQuiesceTestSupport;
import com.ses.backup.quiesce.BackupWriteGate;
import com.ses.config.LoginUser;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.entity.SysUser;
import com.ses.entity.UserSession;
import com.ses.mapper.UserSessionMapper;
import com.ses.mapper.SysUserMapper;
import com.ses.service.security.impl.PersistentSessionServiceImpl;
import jakarta.servlet.http.HttpSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.Duration;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PersistentSessionServiceImplTest {

    @Mock
    private UserSessionMapper userSessionMapper;
    @Mock
    private SysUserMapper sysUserMapper;

    private PersistentSessionServiceImpl service;
    private UsernamePasswordAuthenticationToken authentication;
    private final Clock clock = Clock.fixed(Instant.parse("2026-01-01T00:00:00Z"), ZoneOffset.UTC);

    @BeforeEach
    void setUp() {
        PersistentSessionProperties properties = new PersistentSessionProperties();
        properties.setHashKey("test-session-key");
        properties.setMaxConcurrentSessions(2);
        properties.setIdleTimeoutMinutes(30);
        properties.setMaxLifetimeHours(12);
        OidcSecurityProperties oidcProperties = new OidcSecurityProperties();
        oidcProperties.setTenantId("tenant-a");
        SysUser user = new SysUser();
        user.setId(7L);
        user.setUsername("admin");
        user.setStatus(1);
        org.mockito.Mockito.lenient().when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(user);
        service = new PersistentSessionServiceImpl(userSessionMapper, sysUserMapper, properties, oidcProperties, clock);

        authentication = new UsernamePasswordAuthenticationToken(
                new LoginUser(user, List.of()), null, List.of());
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void sessionIDを平文保存せず登録属性を設定する() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        when(userSessionMapper.selectBySessionHash(anyString(), anyString())).thenReturn(null);
        when(userSessionMapper.selectActiveByUser(anyString(), eq(7L), any())).thenReturn(List.of());

        service.register(request, authentication);

        ArgumentCaptor<UserSession> captor = ArgumentCaptor.forClass(UserSession.class);
        verify(userSessionMapper).insert(captor.capture());
        verify(sysUserMapper).selectByIdForUpdate(7L);
        HttpSession session = request.getSession(false);
        assertNotEquals(session.getId(), captor.getValue().getSessionIdHash());
        assertTrue(Boolean.TRUE.equals(session.getAttribute(PersistentSessionService.TRACKED_ATTRIBUTE)));
        assertNotEquals(null, session.getAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE));
    }

    /** ENT-AUTH-A2（review P2-4(a)）: 照合の後にパスワードが変わっていた login の session は登録しない。 */
    @Test
    void 照合したパスワードが変わっていればsessionを登録しない() {
        SysUser loaded = new SysUser();
        loaded.setId(7L);
        loaded.setUsername("admin");
        loaded.setStatus(1);
        loaded.setPassword("hash-at-login");
        LoginUser principal = LoginUser.forPasswordLogin(loaded, List.of(), "tenant-a");
        principal.eraseCredentials();
        UsernamePasswordAuthenticationToken login = new UsernamePasswordAuthenticationToken(principal, null, List.of());
        SecurityContextHolder.getContext().setAuthentication(login);
        SysUser current = new SysUser();
        current.setId(7L);
        current.setStatus(1);
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(current);

        for (String changed : java.util.Arrays.asList("hash-after-change", null, "")) {
            current.setPassword(changed);
            MockHttpServletRequest request = new MockHttpServletRequest();
            assertThrows(StaleLoginCredentialException.class, () -> service.register(request, login));
            assertNull(request.getSession(false));
        }
        verify(userSessionMapper, never()).insert(any(UserSession.class));

        // 対照: 変わっていなければ登録する（認証の後に hash 自体は消えている）
        current.setPassword("hash-at-login");
        when(userSessionMapper.selectBySessionHash(anyString(), anyString())).thenReturn(null);
        when(userSessionMapper.selectActiveByUser(anyString(), eq(7L), any())).thenReturn(List.of());
        service.register(new MockHttpServletRequest(), login);
        verify(userSessionMapper).insert(any(UserSession.class));
    }

    /**
     * ENT-AUTH-F2: OIDC の照合の後に外部 ID の登録が解除された（別の利用者へ登録し直された）login の session は登録しない。登録の行は利用者行の
     * lock の後で lock して読む（解除と同じ順）。確かめる部品が無ければ登録しない。
     */
    @Test
    void 照合した外部IDの登録が承認済みでなければOIDCのsessionを登録しない() {
        SysUser loaded = new SysUser();
        loaded.setId(7L);
        loaded.setUsername("admin");
        loaded.setStatus(1);
        com.ses.config.OidcLoginUser principal = new com.ses.config.OidcLoginUser(loaded,
                org.mockito.Mockito.mock(org.springframework.security.oauth2.core.oidc.user.OidcUser.class), List.of(), true, 5L);
        UsernamePasswordAuthenticationToken login = new UsernamePasswordAuthenticationToken(principal, null, List.of());
        SecurityContextHolder.getContext().setAuthentication(login);
        assertThrows(StaleLoginCredentialException.class, () -> service.register(new MockHttpServletRequest(), login),
                "確かめる部品が無い");

        com.ses.mapper.UserExternalIdentityMapper links = org.mockito.Mockito.mock(com.ses.mapper.UserExternalIdentityMapper.class);
        service.setExternalIdentityMapper(links);
        com.ses.entity.UserExternalIdentity link = new com.ses.entity.UserExternalIdentity();
        link.setId(5L);
        when(links.selectByIdForUpdate(5L)).thenReturn(link);
        for (Object[] state : new Object[][]{{7L, "REVOKED"}, {7L, "QUARANTINED"}, {8L, "APPROVED"}}) {
            link.setUserId((Long) state[0]);
            link.setReviewStatus((String) state[1]);
            MockHttpServletRequest request = new MockHttpServletRequest();
            assertThrows(StaleLoginCredentialException.class, () -> service.register(request, login), state[1] + "/" + state[0]);
            assertNull(request.getSession(false));
        }
        when(links.selectByIdForUpdate(5L)).thenReturn(null);
        assertThrows(StaleLoginCredentialException.class, () -> service.register(new MockHttpServletRequest(), login));
        verify(userSessionMapper, never()).insert(any(UserSession.class));

        // 対照: 承認済みで同じ利用者なら登録する。利用者行を lock してから登録の行を lock する
        org.mockito.Mockito.clearInvocations(sysUserMapper, links);
        link.setUserId(7L);
        link.setReviewStatus("APPROVED");
        when(links.selectByIdForUpdate(5L)).thenReturn(link);
        when(userSessionMapper.selectBySessionHash(anyString(), anyString())).thenReturn(null);
        when(userSessionMapper.selectActiveByUser(anyString(), eq(7L), any())).thenReturn(List.of());
        service.register(new MockHttpServletRequest(), login);
        verify(userSessionMapper).insert(any(UserSession.class));
        org.mockito.InOrder order = org.mockito.Mockito.inOrder(sysUserMapper, links);
        order.verify(sysUserMapper).selectByIdForUpdate(7L);
        order.verify(links).selectByIdForUpdate(5L);
    }

    /** ENT-AUTH-D A4: 第一要素だけの login は、期限の短い「第二要素の前」の行にし、同時 session の上限に数えず、誰も押し出さない。 */
    @Test
    void 第二要素の前のloginは期限付きの行にし既存のsessionを押し出さない() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        Instant deadline = Instant.parse("2026-01-01T00:10:00Z");
        when(userSessionMapper.selectBySessionHash(anyString(), anyString())).thenReturn(null);

        // 行の種類は引数だけで決める。session の印（並んだ別の確認が消しうる）は読まない
        service.register(request, authentication, new SecondFactorPending(7L, deadline));

        ArgumentCaptor<UserSession> captor = ArgumentCaptor.forClass(UserSession.class);
        verify(userSessionMapper).insert(captor.capture());
        LocalDateTime expected = LocalDateTime.of(2026, 1, 1, 0, 10);
        assertEquals(1, captor.getValue().getSecondFactorPending());
        assertEquals(expected, captor.getValue().getExpiresAt());
        assertEquals(expected, captor.getValue().getIdleExpiresAt());
        verify(userSessionMapper, never()).selectActiveByUser(anyString(), any(), any());
        verify(userSessionMapper, never()).revoke(any(), any(), anyString());
        assertTrue(Boolean.TRUE.equals(request.getSession().getAttribute(PersistentSessionService.TRACKED_ATTRIBUTE)));

        assertThrows(IllegalArgumentException.class, () -> service.register(new MockHttpServletRequest(), authentication, null));
        assertThrows(com.ses.common.exception.BusinessException.class, () -> service.register(new MockHttpServletRequest(),
                authentication, new SecondFactorPending(8L, deadline)));

        // 対照: 第二要素が必須でない login は、session に誰かの印が残っていても、従来どおり上限に数える通常の行
        MockHttpServletRequest ordinary = new MockHttpServletRequest();
        ordinary.getSession(true).setAttribute(SecondFactorPending.SESSION_ATTRIBUTE, new SecondFactorPending(7L, deadline));
        when(userSessionMapper.selectActiveByUser(anyString(), eq(7L), any())).thenReturn(List.of());
        service.register(ordinary, authentication);
        verify(userSessionMapper, org.mockito.Mockito.times(2)).insert(captor.capture());
        assertEquals(0, captor.getValue().getSecondFactorPending());
        assertEquals(LocalDateTime.of(2026, 1, 1, 12, 0), captor.getValue().getExpiresAt());
    }

    @Test
    void 第二要素が済んだ時に初めて上限に数え通常の有効期間にする() {
        UserSession pending = new UserSession();
        pending.setId(50L);
        pending.setUserId(7L);
        pending.setSecondFactorPending(1);
        UserSession newer = new UserSession();
        newer.setId(41L);
        UserSession older = new UserSession();
        older.setId(40L);
        when(userSessionMapper.selectBySessionHash("tenant-a", "first-factor-hash")).thenReturn(pending);
        when(userSessionMapper.selectActiveByUser(eq("tenant-a"), eq(7L), any())).thenReturn(List.of(newer, older));
        LocalDateTime now = LocalDateTime.of(2026, 1, 1, 0, 0);
        when(userSessionMapper.completeSecondFactor(50L, 7L, now, now.plusMinutes(30), now.plusHours(12)))
                .thenReturn(1).thenReturn(0);

        service.completeSecondFactor(authentication, "first-factor-hash");

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(sysUserMapper, userSessionMapper);
        order.verify(sysUserMapper).selectByIdForUpdate(7L);
        order.verify(userSessionMapper).revoke(40L, now, "MAX_CONCURRENT");
        order.verify(userSessionMapper).completeSecondFactor(50L, 7L, now, now.plusMinutes(30), now.plusHours(12));

        // 並んだ別の確認が先に済ませた行は、失効とは区別する（呼出元は session を壊さない）。失効していれば区別しない
        pending.setSecondFactorPending(0);
        assertThrows(SecondFactorAlreadyCompletedException.class,
                () -> service.completeSecondFactor(authentication, "first-factor-hash"));
        pending.setRevokedAt(now);
        StaleLoginCredentialException revoked = assertThrows(StaleLoginCredentialException.class,
                () -> service.completeSecondFactor(authentication, "first-factor-hash"));
        assertEquals(StaleLoginCredentialException.class, revoked.getClass());
    }

    /** 置き換わった login の行だけを、本人のものなら失効させる（session の handle は読み直さない）。 */
    @Test
    void 指定のhandleの本人の行だけを失効させる() {
        UserSession row = new UserSession();
        row.setId(50L);
        row.setUserId(7L);
        when(userSessionMapper.selectBySessionHash("tenant-a", "first-factor-hash")).thenReturn(row);
        service.revokeLogin(authentication, "first-factor-hash", "SECOND_FACTOR_SUPERSEDED");
        verify(userSessionMapper).revoke(50L, LocalDateTime.of(2026, 1, 1, 0, 0), "SECOND_FACTOR_SUPERSEDED");

        row.setUserId(8L);
        service.revokeLogin(authentication, "first-factor-hash", "SECOND_FACTOR_SUPERSEDED");
        service.revokeLogin(authentication, null, "SECOND_FACTOR_SUPERSEDED");
        verify(userSessionMapper, org.mockito.Mockito.times(1)).revoke(any(), any(), anyString());
    }

    @Test
    void 第二要素の完了は失効した行_別人の行_無効な利用者_追跡の無いsessionでは成立しない() {
        UserSession row = new UserSession();
        row.setId(50L);
        row.setUserId(7L);
        when(userSessionMapper.selectBySessionHash("tenant-a", "first-factor-hash")).thenReturn(row);
        when(userSessionMapper.selectActiveByUser(eq("tenant-a"), eq(7L), any())).thenReturn(List.of());
        // 失効・期限切れ・既に済んだ行は CAS が 0 行
        assertThrows(StaleLoginCredentialException.class, () -> service.completeSecondFactor(authentication, "first-factor-hash"));
        row.setUserId(8L);
        assertThrows(StaleLoginCredentialException.class, () -> service.completeSecondFactor(authentication, "first-factor-hash"));
        row.setUserId(7L);
        SysUser disabled = new SysUser();
        disabled.setId(7L);
        disabled.setStatus(0);
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(disabled);
        assertThrows(StaleLoginCredentialException.class, () -> service.completeSecondFactor(authentication, "first-factor-hash"));
        assertThrows(StaleLoginCredentialException.class,
                () -> service.completeSecondFactor(authentication, null));
        verify(userSessionMapper, org.mockito.Mockito.times(1)).completeSecondFactor(any(), any(), any(), any(), any());
    }

    @Test
    void 永続sessionが期限切れならfailClosedする() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        HttpSession session = request.getSession(true);
        session.setAttribute(PersistentSessionService.TRACKED_ATTRIBUTE, Boolean.TRUE);
        session.setAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE, "hashed-session");
        UserSession expired = new UserSession();
        expired.setId(10L);
        expired.setUserId(7L);
        expired.setTenantId("tenant-a");
        expired.setSessionIdHash("hashed-session");
        expired.setIdleExpiresAt(LocalDateTime.of(2025, 12, 31, 23, 59));
        expired.setExpiresAt(LocalDateTime.of(2026, 1, 2, 0, 0));
        when(userSessionMapper.selectBySessionHash("tenant-a", "hashed-session")).thenReturn(expired);

        assertFalse(service.validateAndTouch(request, authentication));
    }

    @Test
    void 同時session上限を超えた場合は最古を失効する() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        UserSession oldest = active(1L, LocalDateTime.of(2025, 12, 1, 0, 0));
        UserSession newest = active(2L, LocalDateTime.of(2025, 12, 31, 0, 0));
        when(userSessionMapper.selectBySessionHash(anyString(), anyString())).thenReturn(null);
        when(userSessionMapper.selectActiveByUser(anyString(), eq(7L), any()))
                .thenReturn(List.of(newest, oldest));

        service.register(request, authentication);

        verify(userSessionMapper).revoke(1L, LocalDateTime.of(2026, 1, 1, 0, 0), "MAX_CONCURRENT");
    }

    @Test
    void 無効ユーザーには永続sessionを発行しない() {
        SysUser disabled = new SysUser();
        disabled.setId(7L);
        disabled.setStatus(0);
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(disabled);

        assertThrows(com.ses.common.exception.BusinessException.class,
                () -> service.register(new MockHttpServletRequest(), authentication));

        verify(userSessionMapper, never()).insert(any(UserSession.class));
    }

    @Test
    void logout時に現在の永続session行を失効する() {
        MockHttpServletRequest request = new MockHttpServletRequest();
        HttpSession httpSession = request.getSession(true);
        httpSession.setAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE, "hashed-session");
        UserSession current = active(10L, LocalDateTime.of(2025, 12, 31, 0, 0));
        current.setSessionIdHash("hashed-session");
        when(userSessionMapper.selectBySessionHash("tenant-a", "hashed-session")).thenReturn(current);

        service.revokeCurrent(request, authentication, "LOGOUT");

        verify(userSessionMapper).revoke(10L, LocalDateTime.of(2026, 1, 1, 0, 0), "LOGOUT");
    }

    private UserSession active(Long id, LocalDateTime issuedAt) {
        UserSession session = new UserSession();
        session.setId(id);
        session.setUserId(7L);
        session.setTenantId("tenant-a");
        session.setSessionIdHash("session-" + id);
        session.setIssuedAt(issuedAt);
        session.setIdleExpiresAt(LocalDateTime.of(2026, 1, 2, 0, 0));
        session.setExpiresAt(LocalDateTime.of(2026, 1, 2, 0, 0));
        return session;
    }

    // ---------------------------------------------------------------- backup の書込み静止の間の idle（RB-QUIESCE U-14）

    /** 試験が進める時計（service と gate の両方に渡す）。 */
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void set(LocalDateTime utc) {
            now = utc.toInstant(ZoneOffset.UTC);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    private static final LocalDateTime T0 = LocalDateTime.of(2026, 1, 1, 9, 0);

    private final MutableClock quiesceClock = new MutableClock(T0.toInstant(ZoneOffset.UTC));
    private PersistentSessionServiceImpl quiesceService;
    private BackupWriteGate gate;

    private void setUpQuiesce() {
        PersistentSessionProperties properties = new PersistentSessionProperties();
        properties.setHashKey("test-session-key");
        properties.setIdleTimeoutMinutes(30);
        properties.setMaxLifetimeHours(12);
        OidcSecurityProperties oidcProperties = new OidcSecurityProperties();
        oidcProperties.setTenantId("tenant-a");
        quiesceService = new PersistentSessionServiceImpl(userSessionMapper, sysUserMapper, properties, oidcProperties,
                quiesceClock);
        gate = BackupQuiesceTestSupport.openGate(false, () -> 0L, quiesceClock);
        quiesceService.setBackupWriteGate(gate);
        BackupQuiesceProperties quiesce = new BackupQuiesceProperties();
        quiesce.setMaxHoldFull(Duration.ofMinutes(60));
        quiesceService.setBackupQuiesceProperties(quiesce);
    }

    /** 追跡している session の要求。holder[0] が空なら新しい session を作って入れ、あれば同じ session を使う。 */
    private MockHttpServletRequest trackedRequest(HttpSession[] holder) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (holder[0] == null) {
            HttpSession session = request.getSession(true);
            session.setAttribute(PersistentSessionService.TRACKED_ATTRIBUTE, Boolean.TRUE);
            session.setAttribute(PersistentSessionService.SESSION_HASH_ATTRIBUTE, "hashed-session");
            holder[0] = session;
        } else {
            request.setSession(holder[0]);
        }
        return request;
    }

    private void stubRow(LocalDateTime idleExpiresAt, LocalDateTime expiresAt) {
        UserSession row = new UserSession();
        row.setId(10L);
        row.setUserId(7L);
        row.setTenantId("tenant-a");
        row.setSessionIdHash("hashed-session");
        row.setIdleExpiresAt(idleExpiresAt);
        row.setExpiresAt(expiresAt);
        when(userSessionMapper.selectBySessionHash("tenant-a", "hashed-session")).thenReturn(row);
    }

    @Test
    void 閉じる前に有効だったsessionは静止の間にidle期限を過ぎても有効でtouchを省き最終利用を持ち越す() {
        setUpQuiesce();
        HttpSession[] session = new HttpSession[1];
        stubRow(T0.plusMinutes(30), T0.plusHours(12));
        quiesceClock.set(T0.plusMinutes(20));
        BackupQuiesceTestSupport.close(gate, 1, Duration.ofMinutes(60));

        quiesceClock.set(T0.plusMinutes(45));
        assertTrue(quiesceService.validateAndTouch(trackedRequest(session), authentication));

        verify(userSessionMapper, never()).touch(any(), any(), any());
        verify(userSessionMapper, never()).touchCarriedOver(any(), any(), any());
        assertEquals(T0.plusMinutes(45), session[0].getAttribute(PersistentSessionService.QUIESCE_LAST_USE_ATTRIBUTE));
    }

    @Test
    void 静止の間に使い続けたsessionは解除の後の最初の要求でも失効せずtouchでidle期限が延び属性を消す() {
        setUpQuiesce();
        HttpSession[] session = new HttpSession[1];
        stubRow(T0.plusMinutes(30), T0.plusHours(12));
        quiesceClock.set(T0.plusMinutes(20));
        BackupQuiesceTestSupport.close(gate, 1, Duration.ofMinutes(60));
        quiesceClock.set(T0.plusMinutes(55));
        assertTrue(quiesceService.validateAndTouch(trackedRequest(session), authentication));

        quiesceClock.set(T0.plusMinutes(70));
        BackupQuiesceTestSupport.reopen(gate, 1);
        when(userSessionMapper.touchCarriedOver(10L, T0.plusMinutes(70), T0.plusMinutes(100))).thenReturn(1);
        assertTrue(quiesceService.validateAndTouch(trackedRequest(session), authentication));

        verify(userSessionMapper).touchCarriedOver(10L, T0.plusMinutes(70), T0.plusMinutes(100));
        verify(userSessionMapper, never()).touch(any(), any(), any());
        assertNull(session[0].getAttribute(PersistentSessionService.QUIESCE_LAST_USE_ATTRIBUTE));
    }

    @Test
    void 静止の間に使わなかったsessionは解除の後に行のidle期限で失効する() {
        setUpQuiesce();
        HttpSession[] session = new HttpSession[1];
        stubRow(T0.plusMinutes(30), T0.plusHours(12));
        quiesceClock.set(T0.plusMinutes(20));
        BackupQuiesceTestSupport.close(gate, 1, Duration.ofMinutes(60));
        quiesceClock.set(T0.plusMinutes(70));
        BackupQuiesceTestSupport.reopen(gate, 1);

        assertFalse(quiesceService.validateAndTouch(trackedRequest(session), authentication));
        verify(userSessionMapper, never()).touchCarriedOver(any(), any(), any());
    }

    @Test
    void 最大保持時間を超えた緩和は無く閉じた時点で期限切れのsessionも通さない() {
        setUpQuiesce();
        stubRow(T0.plusMinutes(30), T0.plusHours(12));
        quiesceClock.set(T0.plusMinutes(20));
        BackupQuiesceTestSupport.close(gate, 1, Duration.ofHours(3));

        // 閉じてから 60 分（最長の保持時間）までは閉じた時刻で判定する
        quiesceClock.set(T0.plusMinutes(80));
        assertTrue(quiesceService.validateAndTouch(trackedRequest(new HttpSession[1]), authentication));
        // 60 分を超えると「今 − 60 分」で判定し、idle 期限（T0+30 分）を過ぎた行は通さない
        quiesceClock.set(T0.plusMinutes(91));
        assertFalse(quiesceService.validateAndTouch(trackedRequest(new HttpSession[1]), authentication));

        // 閉じた時点（T0+40 分）で idle 期限を過ぎていた session は静止の間も通さない
        BackupQuiesceTestSupport.reopen(gate, 1);
        quiesceClock.set(T0.plusMinutes(40));
        BackupQuiesceTestSupport.close(gate, 2, Duration.ofMinutes(60));
        quiesceClock.set(T0.plusMinutes(41));
        assertFalse(quiesceService.validateAndTouch(trackedRequest(new HttpSession[1]), authentication));
    }

    @Test
    void 静止の間も最長の有効期間expires_atは今の時刻で判定する() {
        setUpQuiesce();
        stubRow(T0.plusMinutes(30), T0.plusMinutes(40));
        quiesceClock.set(T0.plusMinutes(20));
        BackupQuiesceTestSupport.close(gate, 1, Duration.ofMinutes(60));

        quiesceClock.set(T0.plusMinutes(39));
        assertTrue(quiesceService.validateAndTouch(trackedRequest(new HttpSession[1]), authentication));
        quiesceClock.set(T0.plusMinutes(41));
        assertFalse(quiesceService.validateAndTouch(trackedRequest(new HttpSession[1]), authentication));
    }

    @Test
    void 静止中のlogoutの失効はlogoutの時点の時刻で取っておき解除の後に書く() {
        setUpQuiesce();
        MockHttpServletRequest request = trackedRequest(new HttpSession[1]);
        quiesceClock.set(T0.plusMinutes(5));

        PersistentSessionService.CapturedRevocation captured = quiesceService.captureCurrent(request, authentication,
                "LOGOUT");

        assertEquals(new PersistentSessionService.CapturedRevocation("tenant-a", "hashed-session", 7L,
                T0.plusMinutes(5), "LOGOUT"), captured);
        verify(userSessionMapper, never()).revoke(any(), any(), any());
        stubRow(T0.plusMinutes(30), T0.plusHours(12));
        quiesceClock.set(T0.plusMinutes(50));
        quiesceService.revokeCaptured(captured);
        verify(userSessionMapper).revoke(10L, T0.plusMinutes(5), "LOGOUT");
        assertTrue(captured.summary().contains("session=hashed-s"));
    }

    /** #1527: 覚えた端末の login は、lock の後の版・ロール・パスワードの変更の要求が合う時だけ、第二要素の済んだ行として登録する。 */
    @Test
    void 覚えた端末のloginはlockの後に版とロールが変わっていれば登録しない() {
        SysUser loaded = new SysUser();
        loaded.setId(7L);
        loaded.setUsername("daily-user");
        loaded.setRole("営業");
        UsernamePasswordAuthenticationToken login = new UsernamePasswordAuthenticationToken(
                new LoginUser(loaded, List.of(), "tenant-a"), null, List.of());
        SecurityContextHolder.getContext().setAuthentication(login);
        SysUser current = new SysUser();
        current.setId(7L);
        current.setStatus(1);
        current.setRole("営業");
        when(sysUserMapper.selectByIdForUpdate(7L)).thenReturn(current);
        assertFalse(service.registerRememberedDevice(new MockHttpServletRequest(), login, 3), "版の行を読む部品が無い");

        com.ses.mapper.UserMfaMapper registrations = org.mockito.Mockito.mock(com.ses.mapper.UserMfaMapper.class);
        service.setUserMfaMapper(registrations);
        for (Integer generation : java.util.Arrays.asList(null, 2, 4)) {
            when(registrations.selectDeviceGenerationForUpdate("tenant-a", 7L)).thenReturn(generation);
            assertFalse(service.registerRememberedDevice(new MockHttpServletRequest(), login, 3), "版=" + generation);
        }
        when(registrations.selectDeviceGenerationForUpdate("tenant-a", 7L)).thenReturn(3);
        for (String role : java.util.Arrays.asList("管理者", "HR", null)) {
            current.setRole(role);
            assertFalse(service.registerRememberedDevice(new MockHttpServletRequest(), login, 3), "ロール=" + role);
        }
        current.setRole("営業");
        current.setPasswordChangeRequired(1);
        MockHttpServletRequest refused = new MockHttpServletRequest();
        assertFalse(service.registerRememberedDevice(refused, login, 3), "パスワードの変更を求められている");
        assertNull(refused.getSession(false));
        verify(userSessionMapper, never()).insert(any(UserSession.class));

        current.setPasswordChangeRequired(0);
        when(userSessionMapper.selectActiveByUser(anyString(), eq(7L), any())).thenReturn(List.of());
        MockHttpServletRequest accepted = new MockHttpServletRequest();
        assertTrue(service.registerRememberedDevice(accepted, login, 3));
        ArgumentCaptor<UserSession> inserted = ArgumentCaptor.forClass(UserSession.class);
        verify(userSessionMapper).insert(inserted.capture());
        assertEquals(0, inserted.getValue().getSecondFactorPending(), "同時sessionの上限に数える行");
        assertEquals(Boolean.TRUE, accepted.getSession(false).getAttribute(PersistentSessionService.TRACKED_ATTRIBUTE));
    }

    /** #1527: 登録・第二要素の完了・要求ごとの延長が、同じ決め方（方式とロール）の長さを使う。 */
    @Test
    void 操作しない時間は登録と第二要素の完了と延長で同じ長さになる() {
        PersistentSessionProperties properties = new PersistentSessionProperties();
        OidcSecurityProperties oidcProperties = new OidcSecurityProperties();
        oidcProperties.setTenantId("tenant-a");
        com.ses.config.LoginModePolicy mode = org.mockito.Mockito.mock(com.ses.config.LoginModePolicy.class);
        when(mode.isLocal()).thenReturn(true);
        MutableClock time = new MutableClock(T0.toInstant(ZoneOffset.UTC));
        PersistentSessionServiceImpl local = new PersistentSessionServiceImpl(userSessionMapper, sysUserMapper, properties,
                oidcProperties, time);
        local.setIdlePolicy(new SessionIdlePolicy(properties, oidcProperties, () -> mode));
        for (String role : List.of("要員", "管理者")) {
            org.mockito.Mockito.reset(userSessionMapper);
            int idle = "管理者".equals(role) ? 30 : 120;
            SysUser user = new SysUser();
            user.setId(7L);
            user.setUsername("daily-user");
            user.setRole(role);
            UsernamePasswordAuthenticationToken login = new UsernamePasswordAuthenticationToken(
                    new LoginUser(user, List.of(), "tenant-a"), null, List.of());
            SecurityContextHolder.getContext().setAuthentication(login);
            time.set(T0);

            when(userSessionMapper.selectActiveByUser(anyString(), eq(7L), any())).thenReturn(List.of());
            local.register(new MockHttpServletRequest(), login);
            ArgumentCaptor<UserSession> inserted = ArgumentCaptor.forClass(UserSession.class);
            verify(userSessionMapper).insert(inserted.capture());
            assertEquals(T0.plusMinutes(idle), inserted.getValue().getIdleExpiresAt());
            assertEquals(T0.plusHours(12), inserted.getValue().getExpiresAt(), "最長の時間は変えない");

            stubRow(T0.plusMinutes(10), T0.plusMinutes(10));
            UserSession pending = userSessionMapper.selectBySessionHash("tenant-a", "hashed-session");
            pending.setSecondFactorPending(1);
            when(userSessionMapper.completeSecondFactor(10L, 7L, T0, T0.plusMinutes(idle), T0.plusHours(12))).thenReturn(1);
            local.completeSecondFactor(login, "hashed-session");

            stubRow(T0.plusMinutes(idle), T0.plusHours(12));
            time.set(T0.plusMinutes(idle - 1));
            when(userSessionMapper.touch(10L, T0.plusMinutes(idle - 1), T0.plusMinutes(2L * idle - 1))).thenReturn(1);
            assertTrue(local.validateAndTouch(trackedRequest(new HttpSession[1]), login));
            time.set(T0.plusMinutes(idle));
            assertFalse(local.validateAndTouch(trackedRequest(new HttpSession[1]), login), "ちょうどの時刻で切れる");
        }
    }
}
