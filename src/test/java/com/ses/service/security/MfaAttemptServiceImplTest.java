package com.ses.service.security;

import com.ses.common.exception.BusinessException;
import com.ses.common.util.SecurityHashUtil;
import com.ses.config.MfaSecurityProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.entity.MfaAttemptGuard;
import com.ses.mapper.MfaAttemptGuardMapper;
import com.ses.service.security.impl.MfaAttemptServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 第二要素の試行の先払い（ENT-AUTH-D2 B4）。並行は H2・MySQL の試験が見る。 */
class MfaAttemptServiceImplTest {

    private static final String HASH_KEY = "test-session-hash-key-0123456789012345";
    private final MfaAttemptGuardMapper mapper = mock(MfaAttemptGuardMapper.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final Clock clock = Clock.fixed(Instant.parse("2026-07-29T12:00:00Z"), ZoneOffset.UTC);
    private final LocalDateTime now = LocalDateTime.now(clock);
    private final MockHttpServletRequest request = new MockHttpServletRequest();
    private MfaAttemptServiceImpl service;

    @BeforeEach
    void setUp() {
        request.setRemoteAddr("192.0.2.10");
        request.getSession(true);
        MfaSecurityProperties mfa = new MfaSecurityProperties();
        mfa.setMaxAttempts(5);
        mfa.setAttemptWindowSeconds(300);
        mfa.setLockSeconds(900);
        PersistentSessionProperties session = new PersistentSessionProperties();
        session.setHashKey(HASH_KEY);
        service = new MfaAttemptServiceImpl(mapper, mfa, session, new OidcSecurityProperties(), clock, transactionManager);
    }

    @Test
    void 照合の前に本人の行をlockして1回分を払う() {
        MfaAttemptGuard user = row(10L, 2, now.minusSeconds(30), "ANY_SESSION", "ANY_SOURCE");

        assertNull(service.reserve(7L, request));

        InOrder order = inOrder(mapper);
        order.verify(mapper).selectByIdForUpdate(10L);
        order.verify(mapper).store(10L, 3, user.getWindowStartedAt(), null, now, 1);
        verify(transactionManager, atLeastOnce()).getTransaction(argThat(
                definition -> definition.getPropagationBehavior() == TransactionDefinition.PROPAGATION_REQUIRES_NEW));
        verify(mapper, never()).insert(any(MfaAttemptGuard.class));
    }

    @Test
    void 上限の回は払った時に止め期限を返し次は払わせない() {
        MfaAttemptGuard user = row(10L, 4, now.minusSeconds(30), "ANY_SESSION", "ANY_SOURCE");
        assertEquals(new MfaAttemptLimit(now.plusSeconds(900), false), service.reserve(7L, request));
        verify(mapper).store(10L, 5, user.getWindowStartedAt(), now.plusSeconds(900), now, 1);

        user.setLockedUntil(now.plusSeconds(900));
        org.mockito.Mockito.clearInvocations(mapper, transactionManager);
        BusinessException refused = assertThrows(BusinessException.class, () -> service.reserve(7L, request));
        assertEquals(429, refused.getCode());
        // 止まっている間の要求は、行の lock も transaction も取らずに断る（接続を1行の待ちで埋めない。ENT-AUTH-E N5）
        verify(mapper, never()).selectByIdForUpdate(any());
        verify(transactionManager, never()).getTransaction(any());
        verify(mapper, never()).store(anyLong(), anyInt(), any(), any(), any(), anyInt());
    }

    @Test
    void windowを過ぎたら数え直し止めた期限を過ぎたら払える() {
        MfaAttemptGuard user = row(10L, 5, now.minusSeconds(300), "ANY_SESSION", "ANY_SOURCE");
        user.setLockedUntil(now);
        assertNull(service.reserve(7L, request));
        verify(mapper).store(10L, 1, now, now, now, 1);
    }

    @Test
    void sessionと接続元のどの行が止まっていても払わずsessionと接続元を変えても本人の行は避けられない() {
        row(10L, 0, null, "ANY_SESSION", "ANY_SOURCE");
        MfaAttemptGuard session = row(11L, 5, now, request.getSession().getId(), "ANY_SOURCE");
        session.setLockedUntil(now.plusMinutes(1));
        assertThrows(BusinessException.class, () -> service.reserve(7L, request));
        session.setLockedUntil(null);
        MfaAttemptGuard source = row(12L, 5, now, "ANY_SESSION", "192.0.2.10");
        source.setLockedUntil(now.plusMinutes(1));
        assertThrows(BusinessException.class, () -> service.reserve(7L, request));
        verify(mapper, never()).store(anyLong(), anyInt(), any(), any(), any(), anyInt());

        MfaAttemptGuard user = row(10L, 5, now, "ANY_SESSION", "ANY_SOURCE");
        user.setLockedUntil(now.plusMinutes(1));
        MockHttpServletRequest another = new MockHttpServletRequest();
        another.setRemoteAddr("198.51.100.20");
        another.getSession(true);
        assertThrows(BusinessException.class, () -> service.reserve(7L, another));
        // 対照: どの行も止まっていなければ払える
        user.setLockedUntil(null);
        service.reserve(7L, another);
        verify(mapper).store(10L, 6, now, now.plusSeconds(900), now, 1);
    }

    @Test
    void 五回目の失敗でsessionと接続元の行も止め最初の失敗では行を作る() {
        row(10L, 5, now, "ANY_SESSION", "ANY_SOURCE");
        row(11L, 4, now.minusSeconds(30), request.getSession().getId(), "ANY_SOURCE");
        when(mapper.insert(any(MfaAttemptGuard.class))).thenAnswer(call -> {
            MfaAttemptGuard created = call.getArgument(0);
            assertEquals(hash("ANY_SESSION"), created.getSessionKeyHash());
            assertEquals(hash("192.0.2.10"), created.getSourceHash());
            created.setId(12L);
            return 1;
        });

        service.recordFailure(7L, request);

        verify(mapper).selectByIdForUpdate(10L);
        verify(mapper).store(11L, 5, now.minusSeconds(30), now.plusSeconds(900), null, 0);
        verify(mapper).store(12L, 1, now, null, null, 0);
        verify(mapper, never()).store(org.mockito.ArgumentMatchers.eq(10L), anyInt(), any(), any(), any(), anyInt());
    }

    @Test
    void 成功したら払った分と止めた期限を全ての行から消す() {
        row(10L, 5, now, "ANY_SESSION", "ANY_SOURCE").setLockedUntil(now.plusSeconds(900));
        row(11L, 4, now, request.getSession().getId(), "ANY_SOURCE");

        service.recordSuccess(7L, request);

        verify(mapper).store(10L, 0, null, null, null, 0);
        verify(mapper).store(11L, 0, null, null, null, 0);
        // 対照: 行が無ければ何もしない
        service.recordSuccess(8L, request);
        verify(mapper, org.mockito.Mockito.times(2)).store(anyLong(), anyInt(), any(), any(), any(), anyInt());
    }

    /** B16: 短い窓で止まらない速さの推測も、24時間で20回で止める（24時間か、管理者の解除まで）。 */
    @Test
    void 長い窓の上限に達したら24時間止め成功は1回分だけを戻す() {
        MfaAttemptGuard user = row(10L, 0, null, "ANY_SESSION", "ANY_SOURCE");
        user.setLongWindowStartedAt(now.minusHours(23));
        user.setLongFailedCount(18);
        assertNull(service.reserve(7L, request));
        verify(mapper).store(10L, 1, now, null, now.minusHours(23), 19);
        user.setLongFailedCount(19);
        assertEquals(new MfaAttemptLimit(now.plusHours(24), true), service.reserve(7L, request));
        verify(mapper).store(10L, 1, now, now.plusHours(24), now.minusHours(23), 20);

        user.setLongFailedCount(20);
        service.recordSuccess(7L, request);
        verify(mapper).store(10L, 0, null, null, now.minusHours(23), 19);

        // 24時間を過ぎたら数え直す
        user.setLongWindowStartedAt(now.minusHours(24));
        assertNull(service.reserve(7L, request));
        verify(mapper).store(10L, 1, now, null, now, 1);
    }

    /** B11: 以前にログインに成功した送信元は、その送信元の行で数える。知らない送信元の誤りで止まっても巻き込まれない。 */
    @Test
    void 知っている送信元は知らない送信元からの停止に巻き込まれない() {
        LoginThrottle throttle = mock(LoginThrottle.class);
        when(throttle.tryAcquire(any(), any(), any())).thenReturn(true);
        when(throttle.isKnownSource(7L, request)).thenReturn(true);
        service.setLoginThrottle(throttle);
        row(10L, 5, now, "ANY_SESSION", "ANY_SOURCE").setLockedUntil(now.plusHours(24));
        row(12L, 0, null, "ANY_SESSION", "192.0.2.10");

        assertNull(service.reserve(7L, request));
        verify(mapper).store(12L, 1, now, null, now, 1);
        verify(throttle).tryAcquire(LoginThrottle.Kind.SECOND_FACTOR, null, request);

        // 対照: 知らない送信元は止まっている。送信元の節流の上限でも断る
        when(throttle.isKnownSource(7L, request)).thenReturn(false);
        assertThrows(BusinessException.class, () -> service.reserve(7L, request));
        when(throttle.isKnownSource(7L, request)).thenReturn(true);
        when(throttle.tryAcquire(any(), any(), any())).thenReturn(false);
        assertEquals(429, assertThrows(BusinessException.class, () -> service.reserve(7L, request)).getCode());
    }

    @Test
    void 本人の最初の試行が並んでも先に作られた行を使う() {
        MfaAttemptGuard created = guard(10L, 0, null);
        when(mapper.selectByScope("default", 7L, hash("ANY_SESSION"), hash("ANY_SOURCE"))).thenReturn(null).thenReturn(created);
        when(mapper.insert(any(MfaAttemptGuard.class))).thenThrow(new DuplicateKeyException("uk_mfa_attempt_scope"));
        when(mapper.selectByIdForUpdate(10L)).thenReturn(created);

        assertNull(service.reserve(7L, request));

        verify(mapper).store(10L, 1, now, null, now, 1);
    }

    private MfaAttemptGuard row(long id, int failed, LocalDateTime window, String session, String source) {
        MfaAttemptGuard guard = guard(id, failed, window);
        when(mapper.selectByScope("default", 7L, hash(session), hash(source))).thenReturn(guard);
        when(mapper.selectByIdForUpdate(id)).thenReturn(guard);
        return guard;
    }

    private static MfaAttemptGuard guard(long id, int failed, LocalDateTime window) {
        MfaAttemptGuard guard = new MfaAttemptGuard();
        guard.setId(id);
        guard.setFailedCount(failed);
        guard.setWindowStartedAt(window);
        return guard;
    }

    private static String hash(String value) {
        return SecurityHashUtil.sha256(HASH_KEY + ":mfa-attempt:" + value);
    }
}
