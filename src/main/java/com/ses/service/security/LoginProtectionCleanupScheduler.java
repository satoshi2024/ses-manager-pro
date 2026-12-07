package com.ses.service.security;

import com.ses.config.AccountRecordProperties;
import com.ses.config.MfaSecurityProperties;
import com.ses.mapper.AccountSecurityEventMapper;
import com.ses.mapper.LoginKnownSourceMapper;
import com.ses.mapper.LoginThrottleMapper;
import com.ses.mapper.UserActivationMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.javacrumbs.shedlock.spring.annotation.SchedulerLock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.function.IntSupplier;

/**
 * 期限を過ぎた設定コードの記録（監査）と、ログインの節流・口座の安全の記録の掃除（ENT-AUTH-E A1・C1、E2）。
 *
 * <ul>
 *   <li>{@code t_login_throttle}: 最後に数えてから1日を過ぎた、鍵付きの hash と回数だけの行。</li>
 *   <li>{@code t_login_known_source}・終わった {@code t_user_activation}・{@code t_account_security_event}: 保存期間（既定 400日）を
 *       過ぎた行。誰が・いつ・何を・なぜは監査に残る。</li>
 * </ul>
 * どれも業務の record ではなく、保全 hold の gate には接続しない（deploy-runbook §4.4 の対象外の一覧に理由がある）。1回の文で消す行数を
 * 限り、要求の lock を長く待たせない。
 */
@Slf4j
@Component
@RequiredArgsConstructor
@EnableConfigurationProperties(AccountRecordProperties.class)
public class LoginProtectionCleanupScheduler {

    static final int BATCH = 1000;
    /** 1回の起動で消す上限（BATCH 件ずつ。残りは次の日）。 */
    static final int MAX_BATCHES = 200;

    private final LoginThrottleMapper loginThrottleMapper;
    private final LoginKnownSourceMapper knownSourceMapper;
    private final UserActivationMapper activationMapper;
    private final AccountSecurityEventMapper eventMapper;
    private final UserActivationService userActivationService;
    private final AccountRecordProperties recordProperties;
    private final Clock clock;

    @Scheduled(cron = "${app.security.login-throttle.cleanup-cron:0 20 4 * * *}", zone = "Asia/Tokyo")
    @SchedulerLock(name = "loginProtectionCleanup", lockAtLeastFor = "PT1M", lockAtMostFor = "PT10M")
    public void cleanup() {
        LocalDateTime idle = LocalDateTime.now(clock).minus(MfaSecurityProperties.LONG_WINDOW);
        LocalDateTime expired = LocalDateTime.now(clock).minusDays(Math.max(AccountRecordProperties.MIN_RETENTION_DAYS,
                recordProperties.getRetentionDays()));
        purge("節流の行", () -> loginThrottleMapper.purge(idle, BATCH));
        purge("知っている送信元", () -> knownSourceMapper.purge(expired, BATCH));
        purge("終わった設定コード", () -> activationMapper.purge(expired, BATCH));
        purge("口座の安全の出来事", () -> eventMapper.purge(expired, BATCH));
        try {
            userActivationService.expireDue();
        } catch (RuntimeException e) {
            log.warn("[設定コード] 期限切れを記録できません: exceptionClass={}", e.getClass().getSimpleName());
        }
    }

    private void purge(String what, IntSupplier batch) {
        try {
            int rounds = 0;
            while (rounds++ < MAX_BATCHES && batch.getAsInt() == BATCH) {
                log.debug("[login] {}を {} 件消しました", what, BATCH);
            }
        } catch (RuntimeException e) {
            log.warn("[login] {}を掃除できません: exceptionClass={}", what, e.getClass().getSimpleName());
        }
    }
}
