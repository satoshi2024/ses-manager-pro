package com.ses.service.security;

import com.ses.config.AccountRecordProperties;
import com.ses.mapper.AccountSecurityEventMapper;
import com.ses.mapper.LoginKnownSourceMapper;
import com.ses.mapper.LoginThrottleMapper;
import com.ses.mapper.UserActivationMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ENT-AUTH-E2: 口座の安全の記録の掃除（保存期間・分割・1つの失敗で残りを止めない）。 */
class LoginProtectionCleanupSchedulerTest {

    private final LoginThrottleMapper throttle = mock(LoginThrottleMapper.class);
    private final LoginKnownSourceMapper knownSources = mock(LoginKnownSourceMapper.class);
    private final UserActivationMapper activations = mock(UserActivationMapper.class);
    private final AccountSecurityEventMapper events = mock(AccountSecurityEventMapper.class);
    private final UserActivationService service = mock(UserActivationService.class);
    private final AccountRecordProperties properties = new AccountRecordProperties();
    private final LoginProtectionCleanupScheduler scheduler = new LoginProtectionCleanupScheduler(throttle, knownSources, activations,
            events, service, properties, Clock.fixed(Instant.parse("2026-11-30T00:00:00Z"), ZoneOffset.UTC));
    private final LocalDateTime now = LocalDateTime.of(2026, 11, 30, 0, 0);

    @Test
    void 保存期間を過ぎた行を分割して消し1つの失敗で残りを止めない() {
        when(throttle.purge(any(), anyInt())).thenThrow(new IllegalStateException("DB"));
        when(knownSources.purge(any(), anyInt())).thenReturn(1000, 1000, 3);
        properties.setRetentionDays(100);
        scheduler.cleanup();
        verify(throttle).purge(now.minusDays(1), 1000);
        verify(knownSources, times(3)).purge(now.minusDays(100), 1000);
        verify(activations).purge(now.minusDays(100), 1000);
        verify(events).purge(now.minusDays(100), 1000);
        verify(service).expireDue();
    }

    @Test
    void 既定は400日で一度に消す量に上限がある() {
        when(events.purge(any(), anyInt())).thenReturn(1000);
        scheduler.cleanup();
        verify(events, times(200)).purge(now.minusDays(400), 1000);
        properties.setRetentionDays(0);
        scheduler.cleanup();
        verify(activations).purge(now.minusDays(90), 1000);
    }
}
