package com.ses.service.security;

import com.ses.config.MfaSecurityProperties;
import com.ses.mapper.LoginThrottleMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;

/**
 * ログインの節流の使われなくなった行の掃除（ENT-AUTH-E C1）。消すのは、最後に数えてから1日を過ぎた、鍵付きの hash と回数だけの行
 * （{@code t_login_throttle}）。本人に結び付く record ではないため、保全 hold の gate には接続しない（deploy-runbook §4.4 の対象外の一覧）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LoginProtectionCleanupScheduler {

    private final LoginThrottleMapper loginThrottleMapper;
    private final Clock clock;

    @Scheduled(cron = "${app.security.login-throttle.cleanup-cron:0 20 4 * * *}", zone = "Asia/Tokyo")
    @SchedulerLock(name = "loginProtectionCleanup", lockAtLeastFor = "PT1M", lockAtMostFor = "PT10M")
    public void cleanup() {
        try {
            loginThrottleMapper.purge(LocalDateTime.now(clock).minus(MfaSecurityProperties.LONG_WINDOW));
        } catch (RuntimeException e) {
            log.warn("[login] 節流の行を掃除できません: exceptionClass={}", e.getClass().getSimpleName());
        }
    }
}
