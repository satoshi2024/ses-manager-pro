package com.ses.config;

import com.ses.common.constant.StatusConstants;
import com.ses.service.security.SecurityNotifier;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本番の管理者の人数の不足を、起動の後に知らせる（ENT-AUTH-F1 裁定4）。初回の bootstrap の完了の後は、日常の管理者が1名以上いれば人数の不足で
 * 起動を止めず、ERROR の log（起動時検査）・metric・管理者の画面の帯・管理者への通知で知らせる。
 *
 * <ul>
 *   <li>metric: {@code ses.auth.administrators{kind=daily|emergency|daily_unenrolled}}（今の人数）と
 *       {@code ses.auth.administrators.short}（不足があれば1）。利用者名・ID は載せない。</li>
 *   <li>帯: 管理者の画面だけに出す（{@code GlobalControllerAdvice}）。直した後は5分以内に消える（起動時検査と同じ照会で数え直す）。</li>
 *   <li>通知: 起動の時の不足を、有効な管理者全員へ1日1回まで（重複を除く key に日付）。</li>
 * </ul>
 * prod の起動時検査（{@link ProductionSecurityConfigurationValidator}）がある時だけ数える。数えられない時は帯を出さない（起動時検査と guard が
 * 閉じる側を受け持つ）。
 */
@Component
public class AdministratorReadinessMonitor {

    private static final Logger log = LoggerFactory.getLogger(AdministratorReadinessMonitor.class);
    private static final Duration REFRESH = Duration.ofMinutes(5);

    private final ObjectProvider<ProductionSecurityConfigurationValidator> validator;
    private final ObjectProvider<SecurityNotifier> notifier;
    private final Clock clock;
    private final AtomicInteger daily = new AtomicInteger(-1);
    private final AtomicInteger emergency = new AtomicInteger(-1);
    private final AtomicInteger unenrolled = new AtomicInteger(0);
    private final AtomicInteger shortage = new AtomicInteger(0);
    private volatile Instant refreshedAt;

    public AdministratorReadinessMonitor(ObjectProvider<ProductionSecurityConfigurationValidator> validator,
                                         ObjectProvider<SecurityNotifier> notifier, ObjectProvider<MeterRegistry> registry,
                                         Clock clock) {
        this.validator = validator;
        this.notifier = notifier;
        this.clock = clock;
        MeterRegistry meters = registry.getIfAvailable();
        if (meters != null) {
            Gauge.builder("ses.auth.administrators", daily, AtomicInteger::get).tag("kind", "daily").register(meters);
            Gauge.builder("ses.auth.administrators", emergency, AtomicInteger::get).tag("kind", "emergency").register(meters);
            Gauge.builder("ses.auth.administrators", unenrolled, AtomicInteger::get).tag("kind", "daily_unenrolled").register(meters);
            Gauge.builder("ses.auth.administrators.short", shortage, AtomicInteger::get).register(meters);
        }
    }

    /**
     * 起動時検査の結果を受ける。
     *
     * @param checks     日常の管理者と緊急の口座の判定
     * @param shortages  起動を続けた人数の不足（無ければ空）
     * @param unenrolledDaily 認証アプリを登録していない日常の管理者（LOCAL の方式だけ）
     */
    public void reportStartup(List<AdministratorConditionCheck> checks, List<String> shortages, int unenrolledDaily) {
        apply(checks, unenrolledDaily);
        if (!shortages.isEmpty()) {
            SecurityNotifier sender = notifier.getIfAvailable();
            if (sender != null) {
                try {
                    sender.administratorsShort(LocalDate.now(clock));
                } catch (RuntimeException e) {
                    log.warn("[管理者] 人数の不足を通知できません: exceptionClass={}", e.getClass().getSimpleName());
                }
            }
        }
    }

    /** 管理者の画面の帯に出す状態（不足が無ければ null）。5分ごとに数え直す。 */
    public Readiness current() {
        Instant now = Instant.now(clock);
        Instant last = refreshedAt;
        if (last == null || !last.plus(REFRESH).isAfter(now)) {
            refresh();
        }
        return shortage.get() == 1 || unenrolled.get() > 0
                ? new Readiness(Math.max(0, daily.get()), Math.max(0, emergency.get()), unenrolled.get(), shortage.get() == 1) : null;
    }

    private void refresh() {
        refreshedAt = Instant.now(clock);
        ProductionSecurityConfigurationValidator source = validator.getIfAvailable();
        if (source == null) {
            return;
        }
        try {
            apply(source.checkAdministratorConditions(), source.countUnenrolledAdministrators());
        } catch (RuntimeException e) {
            log.warn("[管理者] 管理者の人数を数え直せません: exceptionClass={}", e.getClass().getSimpleName());
        }
    }

    private void apply(List<AdministratorConditionCheck> checks, int unenrolledDaily) {
        boolean short_ = false;
        for (AdministratorConditionCheck check : checks) {
            if (check == null || !check.evaluated() || !check.verifiable()) {
                continue;
            }
            (check.condition() == AdministratorConditionCheck.Condition.DAILY_ADMINISTRATORS ? daily : emergency).set(check.count());
            short_ |= !check.satisfied();
        }
        shortage.set(short_ ? 1 : 0);
        unenrolled.set(Math.max(0, unenrolledDaily));
    }

    /** 帯の状態。 */
    public record Readiness(int daily, int emergency, int unenrolled, boolean shortage) {

        /** 必要な人数（帯の文言）。 */
        public int requiredDaily() {
            return ProductionSecurityConfigurationValidator.MIN_DAILY_ADMINISTRATORS;
        }

        public int requiredEmergency() {
            return ProductionSecurityConfigurationValidator.BREAK_GLASS_ADMINISTRATORS;
        }

        /** 帯を出すのは管理者の画面だけ。 */
        public static boolean visibleTo(String role) {
            return StatusConstants.ROLE_ADMIN.equals(role);
        }
    }
}
