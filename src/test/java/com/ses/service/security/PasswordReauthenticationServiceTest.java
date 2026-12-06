package com.ses.service.security;

import com.ses.config.LocalPasswordLoginPolicy;
import com.ses.config.OidcSecurityProperties;
import com.ses.entity.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 再認証のパスワードの照合と失敗の計数（ENT-AUTH-A・A2）。パスワードの種は prod と同じ BCrypt。 */
class PasswordReauthenticationServiceTest {

    private static final String PASSWORD = "Reauth-Password-2026";
    private static final String BREAK_GLASS = "bg-operator";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T03:00:00Z"), ZoneId.of("Asia/Tokyo"));

    private final PasswordEncoder encoder = spy(new BCryptPasswordEncoder(4));
    private final String hash = new BCryptPasswordEncoder(4).encode(PASSWORD);
    private final AccountLockService lock = mock(AccountLockService.class);
    private final OidcSecurityProperties oidc = new OidcSecurityProperties();
    private final PasswordReauthenticationService service = new PasswordReauthenticationService(encoder, lock,
            new LocalPasswordLoginPolicy(oidc), CLOCK);

    @Test
    void 一致すれば通り失敗を数えない() {
        assertThat(service.verify(user(null), PASSWORD)).isTrue();
        verifyNoInteractions(lock);
    }

    @Test
    void 誤りと空のパスワードは利用者IDとtenantで数える() {
        assertThat(service.verify(user(null), "wrong-" + PASSWORD)).isFalse();
        verify(lock).onLoginFailure(51L, "tenant-a");
        assertThat(service.verify(user(null), "")).isFalse();
        verify(lock, times(2)).onLoginFailure(51L, "tenant-a");
    }

    @Test
    void lock中は正しいパスワードも照合せず数えないがlockが過ぎれば照合する() {
        LocalDateTime now = LocalDateTime.now(CLOCK);
        for (String password : new String[] {PASSWORD, "wrong-" + PASSWORD}) {
            assertThat(service.verify(user(now.plusMinutes(1)), password)).isFalse();
        }
        verify(encoder, never()).matches(any(), any());
        verifyNoInteractions(lock);

        assertThat(service.verify(user(now), PASSWORD)).as("期限ちょうどは lock ではない（login と同じ）").isTrue();
        assertThat(service.verify(user(now.minusSeconds(1)), PASSWORD)).isTrue();
    }

    /** review P2-2: OIDC だけの環境の OIDC の利用者は、数えず lock も見ずに比べるだけ（従来どおり）。 */
    @Test
    void パスワードがloginに使えない利用者は数えずlockも見ずに比べるだけにする() {
        oidc.setLocalLoginEnabled(false);
        oidc.setBreakGlassUsernames(Set.of(BREAK_GLASS));
        LocalDateTime future = LocalDateTime.now(CLOCK).plusMinutes(20);

        for (int attempt = 0; attempt < AccountLockService.MAX_FAILED + 1; attempt++) {
            assertThat(service.verify(user(null), "wrong-" + attempt)).isFalse();
        }
        assertThat(service.verify(user(future), PASSWORD)).as("残っている lock も見ない").isTrue();
        assertThat(service.verify(user(future), "wrong")).isFalse();
        verifyNoInteractions(lock);

        // 対照: 同じ環境でも、パスワードが login に使える口座は数え、lock を見る
        for (String username : new String[] {BREAK_GLASS, "BG-Operator", "admin"}) {
            SysUser usable = user(null);
            usable.setUsername(username);
            assertThat(service.verify(usable, "wrong")).isFalse();
            usable.setLockedUntil(future);
            assertThat(service.verify(usable, PASSWORD)).as("%s は lock を見る", username).isFalse();
        }
        verify(lock, times(3)).onLoginFailure(51L, "tenant-a");
    }

    @Test
    void 利用者やパスワードが無ければ照合せず数えずに拒否する() {
        assertThat(service.verify(null, PASSWORD)).isFalse();
        assertThat(service.verify(user(null), null)).isFalse();
        SysUser withoutPassword = user(null);
        withoutPassword.setPassword(null);
        assertThat(service.verify(withoutPassword, PASSWORD)).isFalse();
        verify(encoder, never()).matches(any(), any());
        verifyNoInteractions(lock);
    }

    /** 失敗を記録できなければ例外のまま（再認証は成立しない）。 */
    @Test
    void 失敗を記録できなければ再認証を成立させず例外にする() {
        doThrow(new IllegalStateException("db unavailable")).when(lock).onLoginFailure(51L, "tenant-a");
        assertThatThrownBy(() -> service.verify(user(null), "wrong")).isInstanceOf(IllegalStateException.class);
    }

    /** bootstrap session の本人の変更が使う「比べるだけ」は、使える利用者でも数えず lock も見ない。 */
    @Test
    void 比べるだけの照合は数えずlockも見ない() {
        SysUser locked = user(LocalDateTime.now(CLOCK).plusMinutes(20));
        assertThat(service.matches(locked, PASSWORD)).isTrue();
        assertThat(service.matches(locked, "wrong")).isFalse();
        assertThat(service.matches(null, PASSWORD)).isFalse();
        verifyNoInteractions(lock);
    }

    /** ENT-AUTH-E C1・B11: 照合の前に節流を払い、上限なら照合も計数もしない。知っている送信元では停止を見ない。 */
    @Test
    void 照合の前に節流を払い知っている送信元では停止を見ない() {
        LoginThrottle throttle = mock(LoginThrottle.class);
        service.setLoginThrottle(throttle);
        MockHttpServletRequest request = new MockHttpServletRequest();
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
        try {
            assertThat(service.verify(user(null), PASSWORD)).as("上限").isFalse();
            verify(encoder, never()).matches(any(), any());
            verifyNoInteractions(lock);
            when(throttle.tryAcquire(LoginThrottle.Kind.REAUTH, "user:51", request)).thenReturn(true);
            assertThat(service.verify(user(null), PASSWORD)).isTrue();
            verify(throttle).succeed(LoginThrottle.Kind.REAUTH, "user:51", request);
            LocalDateTime future = LocalDateTime.now(CLOCK).plusMinutes(20);
            assertThat(service.verify(user(future), PASSWORD)).as("知らない送信元").isFalse();
            when(throttle.isKnownSource(51L, request)).thenReturn(true);
            assertThat(service.verify(user(future), PASSWORD)).as("知っている送信元").isTrue();
        } finally {
            RequestContextHolder.resetRequestAttributes();
        }
    }

    private SysUser user(LocalDateTime lockedUntil) {
        SysUser user = new SysUser();
        user.setId(51L);
        user.setUsername("ordinary-user");
        user.setTenantId("tenant-a");
        user.setPassword(hash);
        user.setLockedUntil(lockedUntil);
        return user;
    }
}
