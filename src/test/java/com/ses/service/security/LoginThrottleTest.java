package com.ses.service.security;

import com.ses.common.util.ClientIpResolver;
import com.ses.config.LoginThrottleProperties;
import com.ses.config.OidcSecurityProperties;
import com.ses.config.PersistentSessionProperties;
import com.ses.mapper.LoginKnownSourceMapper;
import com.ses.mapper.LoginThrottleMapper;
import com.ses.mapper.LoginThrottleMapper.Row;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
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
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** ENT-AUTH-E C1: 送信元と送信元×口座の節流（先払い・成功で戻す・口座の有無に依らない）。 */
class LoginThrottleTest {

    private final Map<String, Row> rows = new LinkedHashMap<>();
    private final LoginThrottleMapper mapper = mock(LoginThrottleMapper.class);
    private final LoginKnownSourceMapper knownSources = mock(LoginKnownSourceMapper.class);
    private final LoginThrottleProperties properties = new LoginThrottleProperties();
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
                new ClientIpResolver(""), mock(PlatformTransactionManager.class), new Clock() {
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
        assertThat(throttle.isKnownSource(1L, request("192.0.2.77"))).isTrue();
        assertThat(throttle.isKnownSource(1L, null)).isFalse();
        assertThat(throttle.isKnownSource(null, request("192.0.2.77"))).isFalse();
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
