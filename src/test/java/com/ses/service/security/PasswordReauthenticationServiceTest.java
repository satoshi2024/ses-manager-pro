package com.ses.service.security;

import com.ses.entity.SysUser;
import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** 再認証のパスワードの照合と失敗の計数（ENT-AUTH-A）。パスワードの種は prod と同じ BCrypt。 */
class PasswordReauthenticationServiceTest {

    private static final String PASSWORD = "Reauth-Password-2026";
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-29T03:00:00Z"), ZoneId.of("Asia/Tokyo"));

    private final PasswordEncoder encoder = spy(new BCryptPasswordEncoder(4));
    private final String hash = new BCryptPasswordEncoder(4).encode(PASSWORD);
    private final PasswordReauthenticationFailureRecorder recorder = mock(PasswordReauthenticationFailureRecorder.class);
    private final PasswordReauthenticationService service = new PasswordReauthenticationService(encoder, recorder, CLOCK);

    @Test
    void 一致すれば通り失敗を数えない() {
        assertThat(service.verify(user(null), PASSWORD)).isTrue();
        verifyNoInteractions(recorder);
    }

    @Test
    void 誤りと空のパスワードは利用者IDとtenantで数える() {
        assertThat(service.verify(user(null), "wrong-" + PASSWORD)).isFalse();
        verify(recorder).record(51L, "tenant-a");
        assertThat(service.verify(user(null), "")).isFalse();
        verify(recorder, org.mockito.Mockito.times(2)).record(51L, "tenant-a");
    }

    @Test
    void lock中は正しいパスワードも照合せず数えないがlockが過ぎれば照合する() {
        LocalDateTime now = LocalDateTime.now(CLOCK);
        for (String password : new String[] {PASSWORD, "wrong-" + PASSWORD}) {
            assertThat(service.verify(user(now.plusMinutes(1)), password)).isFalse();
        }
        verify(encoder, never()).matches(any(), any());
        verifyNoInteractions(recorder);

        assertThat(service.verify(user(now), PASSWORD)).as("期限ちょうどは lock ではない（login と同じ）").isTrue();
        assertThat(service.verify(user(now.minusSeconds(1)), PASSWORD)).isTrue();
    }

    @Test
    void 利用者やパスワードが無ければ照合せず拒否する() {
        assertThat(service.verify(null, PASSWORD)).isFalse();
        assertThat(service.verify(user(null), null)).isFalse();
        SysUser withoutPassword = user(null);
        withoutPassword.setPassword(null);
        assertThat(service.verify(withoutPassword, PASSWORD)).isFalse();
        verify(encoder, never()).matches(any(), any());
    }

    /** 失敗を記録できなければ例外のまま（再認証は成立しない）。 */
    @Test
    void 失敗を記録できなければ再認証を成立させず例外にする() {
        doThrow(new IllegalStateException("db unavailable")).when(recorder).record(51L, "tenant-a");
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.verify(user(null), "wrong"))
                .isInstanceOf(IllegalStateException.class);
    }

    private SysUser user(LocalDateTime lockedUntil) {
        SysUser user = new SysUser();
        user.setId(51L);
        user.setTenantId("tenant-a");
        user.setPassword(hash);
        user.setLockedUntil(lockedUntil);
        return user;
    }
}
