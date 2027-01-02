package com.ses.service.portal.impl;

import com.ses.config.MfaSecurityProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * ポータルの二段階認証コードの試行の制限（利用者ごと）。回数と時間は社内の {@code MfaAttemptService} と同じ設定
 * （{@link MfaSecurityProperties}。既定 5分で5回 → 15分、24時間で20回 → 24時間）を使う。
 *
 * <p>照合の前に {@link #tryReserve} で1回分を払い、成功したら {@link #recordSuccess} で戻す。照合の後に数える形では、
 * 並行する要求が全て上限の確認を通ってから照合でき、上限の回数を超えて推測できる。</p>
 *
 * <p>社内の試行の表（{@code sys_user} のID）とはIDの体系が別なので、表を共用しない。portalの他の制限（rate limit・loginの
 * ロック）と同じく単一インスタンス運用向けのインメモリで、複数インスタンス展開時は共有storeへ置き換えること。</p>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class PortalMfaAttemptGuard {

    private final MfaSecurityProperties properties;
    private final Clock clock;

    /** portal user ID → 試行の状態。実在する利用者の分しか作らない。 */
    private final Map<Long, State> states = new ConcurrentHashMap<>();

    private record State(int failed, long windowStartedAt, int longFailed, long longWindowStartedAt, long lockedUntil) {
    }

    /** 1回の試行を払う。止まっている間は払わずに false を返す（呼出元は照合せずに断る）。 */
    public boolean tryReserve(Long portalUserId) {
        long now = clock.millis();
        boolean[] reserved = {false};
        states.compute(portalUserId, (id, prev) -> {
            if (prev != null && prev.lockedUntil() > now) {
                return prev;
            }
            reserved[0] = true;
            return count(id, prev, now);
        });
        return reserved[0];
    }

    /** 払った試行の照合が成功した。短い窓の失敗とロックを消す（長い窓は、この試行の分だけを戻す）。 */
    public void recordSuccess(Long portalUserId) {
        states.computeIfPresent(portalUserId, (id, prev) -> {
            int longFailed = prev.longFailed() - 1;
            return longFailed <= 0 ? null : new State(0, 0L, longFailed, prev.longWindowStartedAt(), 0L);
        });
    }

    /** 管理者の解除（MFAリセット）。回数とロックを全て消す。 */
    public void release(Long portalUserId) {
        states.remove(portalUserId);
    }

    private State count(Long portalUserId, State prev, long now) {
        boolean newWindow = prev == null || prev.failed() == 0
                || now - prev.windowStartedAt() >= properties.getAttemptWindowSeconds() * 1000L;
        boolean newLongWindow = prev == null
                || now - prev.longWindowStartedAt() >= MfaSecurityProperties.LONG_WINDOW.toMillis();
        int failed = newWindow ? 1 : prev.failed() + 1;
        int longFailed = newLongWindow ? 1 : prev.longFailed() + 1;
        long lockedUntil = 0L;
        if (longFailed >= properties.getLongWindowMaxAttempts()) {
            lockedUntil = now + MfaSecurityProperties.LONG_WINDOW.toMillis();
        } else if (failed >= properties.getMaxAttempts()) {
            lockedUntil = now + properties.getLockSeconds() * 1000L;
        }
        if (lockedUntil > 0L) {
            log.warn("portalの二段階認証コードの試行が上限に達しました: userId={} 短い窓={}回 24時間={}回",
                    portalUserId, failed, longFailed);
        }
        return new State(failed, newWindow ? now : prev.windowStartedAt(),
                longFailed, newLongWindow ? now : prev.longWindowStartedAt(), lockedUntil);
    }
}
