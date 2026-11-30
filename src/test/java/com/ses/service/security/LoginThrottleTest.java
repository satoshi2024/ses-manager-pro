package com.ses.service.security;

import com.ses.common.util.ClientIpResolver;
import com.ses.config.LoginThrottleFilter;
import com.ses.config.LoginThrottleProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.mapper.LoginKnownSourceMapper;
import com.ses.mapper.LoginThrottleMapper;
import com.ses.mapper.LoginThrottleMapper.Row;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.transaction.PlatformTransactionManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ENT-AUTH-E C1: 送信元と送信元×口座の節流（先払い・成功で戻す・口座の有無に依らない）。 */
class LoginThrottleTest {

    private final Map<String, Row> rows = new LinkedHashMap<>();
    private final LoginThrottleMapper mapper = mock(LoginThrottleMapper.class);
    private final LoginKnownSourceMapper knownSources = mock(LoginKnownSourceMapper.class);
    private final LoginThrottleProperties properties = new LoginThrottleProperties();
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private Instant now = Instant.parse("2026-11-30T00:00:00Z");
    private LoginThrottle throttle;

    @BeforeEach
    void setUp() {
        when(mapper.select(anyString(), anyString(), anyString(), anyString())).thenAnswer(
                call -> rows.get(call.getArgument(1) + "/" + call.getArgument(2) + "/" + call.getArgument(3)));
        when(mapper.insert(anyString(), anyString(), anyString(), anyString(), any())).thenAnswer(call -> {
            rows.put(call.getArgument(1) + "/" + call.getArgument(2) + "/" + call.getArgument(3),
                    new Row(rows.size() + 1L, null, 0, null));
            return 1;
        });
        when(mapper.selectForUpdate(anyLong())).thenAnswer(call -> rows.values().stream()
                .filter(row -> row.id().equals(call.getArgument(0))).findFirst().orElse(null));
        when(mapper.store(anyLong(), any(), anyInt(), any(), any())).thenAnswer(call -> {
            rows.replaceAll((key, row) -> row.id().equals(call.getArgument(0))
                    ? new Row(row.id(), call.getArgument(1), call.getArgument(2), call.getArgument(3)) : row);
            return 1;
        });
        PersistentSessionProperties session = new PersistentSessionProperties();
        session.setHashKey("test-session-hash-key");
        throttle = new LoginThrottle(mapper, knownSources, properties, session, new OidcSecurityProperties(),
                new ClientIpResolver(""), transactionManager, new Clock() {
            @Override
            public ZoneId getZone() {
                return ZoneOffset.UTC;
            }

            @Override
            public Clock withZone(ZoneId zone) {
                return this;
            }

            @Override
            public Instant instant() {
                return now;
            }
        });
    }

    @Test
    void 送信元と口座の組は10回で止まり別の口座と別の送信元は止まらない() {
        for (int i = 0; i < 10; i++) {
            assertThat(login("user-a", "192.0.2.1")).as("%d回目", i + 1).isTrue();
        }
        assertThat(login("user-a", "192.0.2.1")).isFalse();
        assertThat(login(" USER-A ", "192.0.2.1")).as("表記の違い").isFalse();
        assertThat(login("ｕｓｅｒ-a", "192.0.2.1")).as("全角").isFalse();
        assertThat(login("user-b", "192.0.2.1")).isTrue();
        assertThat(login("user-a", "192.0.2.2")).as("別の送信元").isTrue();
        now = now.plus(Duration.ofMinutes(15));
        assertThat(login("user-a", "192.0.2.1")).as("期限を過ぎた").isTrue();
    }

    @Test
    void 成功は口座の分を消し送信元の分を1つ戻すので社員が同じ送信元に乗っても止まらない() {
        for (int i = 0; i < 1000; i++) {
            assertThat(login("employee-" + i, "203.0.113.1")).isTrue();
            throttle.succeed(LoginThrottle.Kind.LOGIN, "employee-" + i, request("203.0.113.1"));
        }
        for (int i = 0; i < 9; i++) {
            assertThat(login("user-a", "203.0.113.1")).isTrue();
        }
        throttle.succeed(LoginThrottle.Kind.LOGIN, "user-a", request("203.0.113.1"));
        assertThat(login("user-a", "203.0.113.1")).isTrue();
    }

    @Test
    void 多くの名前を試す送信元は300回で止まる() {
        for (int i = 0; i < 300; i++) {
            assertThat(login("name-" + i, "198.51.100.1")).isTrue();
        }
        assertThat(login("another", "198.51.100.1")).isFalse();
        assertThat(login("another", "198.51.100.2")).isTrue();
    }

    @Test
    void 設定コードとmetricsは送信元ごとに30回で止まり種類は互いに数えない() {
        for (LoginThrottle.Kind kind : new LoginThrottle.Kind[]{LoginThrottle.Kind.ACTIVATION, LoginThrottle.Kind.METRICS}) {
            for (int i = 0; i < 30; i++) {
                assertThat(throttle.tryAcquire(kind, null, request("192.0.2.1"))).isTrue();
            }
            assertThat(throttle.tryAcquire(kind, null, request("192.0.2.1"))).isFalse();
        }
        assertThat(login("user-a", "192.0.2.1")).isTrue();
    }

    /** ENT-AUTH-E2 P3-10: IPv6 は /64 を1つの送信元とする（1人が持つ 2^64 個の address で上限を避けられない）。 */
    @Test
    void IPv6の送信元は64bitの接頭辞でまとめる() {
        for (int i = 0; i < 10; i++) {
            assertThat(login("user-a", "2001:db8:1:2::" + Integer.toHexString(i + 1))).isTrue();
        }
        assertThat(login("user-a", "2001:db8:1:2:ffff:ffff:ffff:ffff")).isFalse();
        assertThat(login("user-a", "2001:db8:1:3::1")).isTrue();
        // IPv4 を写した address は IPv4 と同じ送信元
        for (int i = 0; i < 10; i++) {
            assertThat(login("user-b", i % 2 == 0 ? "192.0.2.50" : "::ffff:192.0.2.50")).isTrue();
        }
        assertThat(login("user-b", "192.0.2.50")).isFalse();
    }

    /** ENT-AUTH-E2 P1-2: 再認証は送信元×口座だけを数え、送信元の合計を見ない（1人が同じ NAT の全員の再認証を止められないように）。 */
    @Test
    void 再認証は送信元の合計を見ない() {
        for (int i = 0; i < 400; i++) {
            assertThat(throttle.tryAcquire(LoginThrottle.Kind.REAUTH, "user:" + i, request("203.0.113.9"))).isTrue();
        }
        for (int i = 0; i < 9; i++) {
            assertThat(throttle.tryAcquire(LoginThrottle.Kind.REAUTH, "user:1", request("203.0.113.9"))).isTrue();
        }
        assertThat(throttle.tryAcquire(LoginThrottle.Kind.REAUTH, "user:1", request("203.0.113.9"))).isFalse();
    }

    /** metrics は DB を使わない（DB の障害・接続の枯渇・backup の静止の間も採れる）。成功は1つ戻す。 */
    @Test
    void metricsの節流はDBを使わず成功で戻る() {
        when(mapper.select(anyString(), anyString(), anyString(), anyString())).thenThrow(new IllegalStateException("DB"));
        for (int i = 0; i < 100; i++) {
            assertThat(throttle.tryAcquire(LoginThrottle.Kind.METRICS, null, request("192.0.2.9"))).isTrue();
            throttle.succeed(LoginThrottle.Kind.METRICS, null, request("192.0.2.9"));
        }
        for (int i = 0; i < 30; i++) {
            assertThat(throttle.tryAcquire(LoginThrottle.Kind.METRICS, null, request("192.0.2.9"))).isTrue();
        }
        assertThat(throttle.tryAcquire(LoginThrottle.Kind.METRICS, null, request("192.0.2.9"))).isFalse();
        assertThat(throttle.tryAcquire(LoginThrottle.Kind.METRICS, null, request("192.0.2.10"))).isTrue();
        now = now.plus(Duration.ofMinutes(15));
        assertThat(throttle.tryAcquire(LoginThrottle.Kind.METRICS, null, request("192.0.2.9"))).isTrue();
        assertThat(rows).isEmpty();
    }

    /** 入口: 上限の login は照合（chain）へ進まず、誤りと同じ応答。login の画面は数えない。 */
    @Test
    void 上限のloginは照合へ進まない() throws Exception {
        AuthenticationMetrics metrics = mock(AuthenticationMetrics.class);
        LoginThrottleFilter filter = new LoginThrottleFilter(provider(throttle), provider(metrics));
        int[] checked = {0};
        FilterChain chain = (request, response) -> checked[0]++;
        for (int i = 0; i < 12; i++) {
            MockHttpServletRequest login = request("192.0.2.30");
            login.setServletPath("/login");
            login.addParameter("username", "user-a");
            MockHttpServletResponse response = new MockHttpServletResponse();
            filter.doFilter(login, response, chain);
            assertThat(response.getRedirectedUrl()).isEqualTo(i < 10 ? null : "/login?error");
        }
        assertThat(checked[0]).isEqualTo(10);
        verify(metrics, times(2)).loginFailed(AuthenticationMetrics.LoginFailure.THROTTLED);
        MockHttpServletRequest page = new MockHttpServletRequest("GET", "/login");
        page.setServletPath("/login");
        page.setRemoteAddr("192.0.2.30");
        filter.doFilter(page, new MockHttpServletResponse(), chain);
        assertThat(checked[0]).as("login の画面は数えない").isEqualTo(11);
    }

    @Test
    void 信頼するproxyの設定が無い時は転送の見出しで送信元を替えられない() {
        for (int i = 0; i < 10; i++) {
            MockHttpServletRequest spoofed = request("10.0.0.1");
            spoofed.addHeader("X-Forwarded-For", "192.0.2." + i);
            assertThat(throttle.tryAcquire(LoginThrottle.Kind.LOGIN, "user-a", spoofed)).isTrue();
        }
        MockHttpServletRequest spoofed = request("10.0.0.1");
        spoofed.addHeader("X-Forwarded-For", "192.0.2.200");
        assertThat(throttle.tryAcquire(LoginThrottle.Kind.LOGIN, "user-a", spoofed)).isFalse();
    }

    @Test
    void 行は利用者名と送信元を平文で持たず送信元の分からない要求は知っている送信元にならない() {
        login("secret-user", "192.0.2.77");
        assertThat(rows.keySet()).allSatisfy(key -> assertThat(key).doesNotContain("secret-user").doesNotContain("192.0.2.77"));
        when(knownSources.count(anyString(), any(), anyString(), any(LocalDateTime.class))).thenReturn(1);
        com.ses.mapper.SysUserMapper users = mock(com.ses.mapper.SysUserMapper.class);
        com.ses.entity.SysUser user = new com.ses.entity.SysUser();
        user.setUsername("user-a");
        when(users.selectById(1L)).thenReturn(user);
        assertThat(throttle.isKnownSource(1L, request("192.0.2.77"))).as("緊急の口座かを確かめられない").isFalse();
        throttle.setSysUserMapper(users);
        assertThat(throttle.isKnownSource(1L, request("192.0.2.77"))).isTrue();
        assertThat(throttle.isKnownSource(1L, null)).isFalse();
        assertThat(throttle.isKnownSource(null, request("192.0.2.77"))).isFalse();
    }

    /** ENT-AUTH-E3 P3-7: 停止の監査は、断った最初の1回だけ（印を付けられた時だけ）。上限ちょうどの成功は残さず、成功で戻せば停止も無い。 */
    @Test
    void 停止の監査は断った最初の1回だけで上限の回の成功では残らない() {
        com.ses.service.AuditLogService audit = mock(com.ses.service.AuditLogService.class);
        throttle.setAuditLogService(audit);
        when(mapper.markRefused(anyLong(), anyInt())).thenAnswer(call -> {
            Row marked = rows.values().stream().filter(row -> row.id().equals(call.getArgument(0))
                    && row.attemptCount().equals(call.getArgument(1)) && row.blockedUntil() != null).findFirst().orElse(null);
            if (marked == null) {
                return 0;
            }
            rows.replaceAll((key, row) -> row == marked
                    ? new Row(row.id(), row.windowStartedAt(), row.attemptCount() + 1, row.blockedUntil()) : row);
            return 1;
        });
        for (int i = 0; i < 10; i++) {
            login("user-a", "192.0.2.1");
        }
        throttle.succeed(LoginThrottle.Kind.LOGIN, "user-a", request("192.0.2.1"));
        assertThat(login("user-a", "192.0.2.1")).isTrue();
        verify(audit, times(0)).record(any(), any(), any(), anyInt(), any(), org.mockito.ArgumentMatchers.anyBoolean());
        for (int i = 0; i < 12; i++) {
            login("user-a", "192.0.2.1");
        }
        verify(audit, times(1)).record(eq("user-a"), eq("AUTH"), org.mockito.ArgumentMatchers.contains("scope=ACCOUNT"), eq(429),
                eq("LOGIN_THROTTLED"), eq(false));
        // ENT-AUTH-E4 P2-1: 印を付けた後の拒否は、行の lock も transaction も使わない（停止の間の洪水が1行の待ちで接続を埋めない）
        verify(mapper, times(1)).markRefused(anyLong(), anyInt());
        org.mockito.Mockito.clearInvocations(mapper, transactionManager);
        for (int i = 0; i < 12; i++) {
            assertThat(login("user-a", "192.0.2.1")).isFalse();
        }
        verify(mapper, times(0)).markRefused(anyLong(), anyInt());
        verify(mapper, times(0)).selectForUpdate(anyLong());
        org.mockito.Mockito.verifyNoInteractions(transactionManager);
        // 断った印を付けた行も、成功で1つ戻せば上限より少ない
        for (int i = 0; i < 300; i++) {
            login("name-" + i, "198.51.100.1");
        }
        assertThat(login("another", "198.51.100.1")).isFalse();
        throttle.succeed(LoginThrottle.Kind.LOGIN, "name-299", request("198.51.100.1"));
        assertThat(login("another", "198.51.100.1")).isTrue();
    }

    /** ENT-AUTH-E4 P2-2: 利用者名「*」と「＊」の行は、送信元の合計の行と別（送信元の合計の解除は口座の行に触れない）。 */
    @Test
    void 利用者名のアスタリスクは送信元の合計の行と衝突しない() {
        for (int i = 0; i < 20; i++) {
            login("*", "203.0.113.50");
            login("\uFF0A", "203.0.113.50");
        }
        assertThat(login("*", "203.0.113.50")).as("その名前の枠は止まる").isFalse();
        assertThat(login("colleague", "203.0.113.50")).as("同じ送信元の別の人").isTrue();
        throttle.releaseSources();
        org.mockito.ArgumentCaptor<String> released = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(mapper).releaseAccount(anyString(), released.capture());
        throttle.releaseAccount(1L, "*");
        verify(mapper, times(1)).releaseAccount(anyString(), eq(released.getValue()));
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> provider(T value) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(value);
        return provider;
    }

    private boolean login(String account, String source) {
        return throttle.tryAcquire(LoginThrottle.Kind.LOGIN, account, request(source));
    }

    private static MockHttpServletRequest request(String source) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/login");
        request.setRemoteAddr(source);
        return request;
    }
}
