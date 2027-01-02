package com.ses.service.portal.impl;

import com.ses.config.MfaSecurityProperties;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** ポータルの二段階認証コードの試行の制限（短い窓・24時間の窓・成功・解除・並行）。 */
class PortalMfaAttemptGuardTest {

    private static final Long USER = 1L;

    private final MovableClock clock = new MovableClock();
    private final PortalMfaAttemptGuard guard = new PortalMfaAttemptGuard(new MfaSecurityProperties(), clock);

    @Test
    void 五回で止まり15分過ぎると試せる() {
        fail(5);
        assertFalse(guard.tryReserve(USER));
        assertTrue(guard.tryReserve(2L), "他の利用者は止めない");
        clock.advance(Duration.ofMinutes(15).minusMillis(1));
        assertFalse(guard.tryReserve(USER));
        clock.advance(Duration.ofMillis(1));
        assertTrue(guard.tryReserve(USER));
    }

    @Test
    void 五分の窓を過ぎた失敗は短い窓に数えない() {
        fail(4);
        clock.advance(Duration.ofMinutes(5));
        fail(4);
        assertTrue(guard.tryReserve(USER));
    }

    @Test
    void 間隔を空けても24時間で20回で止まる() {
        for (int i = 0; i < 20; i++) {
            assertTrue(guard.tryReserve(USER), "試行" + (i + 1));
            clock.advance(Duration.ofMinutes(5));
        }
        clock.advance(Duration.ofHours(23));
        assertFalse(guard.tryReserve(USER));
        clock.advance(Duration.ofHours(1));
        assertTrue(guard.tryReserve(USER));
    }

    @Test
    void 成功は短い窓を消すが24時間の失敗は残す() {
        for (int round = 0; round < 4; round++) {
            fail(4);
            assertTrue(guard.tryReserve(USER));
            guard.recordSuccess(USER);
        }
        // 16回の失敗が残っているため、あと4回で24時間止まる
        fail(4);
        clock.advance(Duration.ofHours(1));
        assertFalse(guard.tryReserve(USER));
    }

    @Test
    void 解除するとすぐ試せる() {
        fail(5);
        guard.release(USER);
        assertTrue(guard.tryReserve(USER));
    }

    @Test
    void 並行しても上限の回数しか照合へ進めない() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger reserved = new AtomicInteger();
        try {
            for (int i = 0; i < 64; i++) {
                pool.submit(() -> {
                    start.await();
                    if (guard.tryReserve(USER)) {
                        reserved.incrementAndGet();
                    }
                    return null;
                });
            }
            start.countDown();
        } finally {
            pool.shutdown();
        }
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS));
        assertEquals(5, reserved.get());
    }

    private void fail(int times) {
        for (int i = 0; i < times; i++) {
            assertTrue(guard.tryReserve(USER), "試行" + (i + 1));
        }
    }

    private static final class MovableClock extends Clock {
        private Instant now = Instant.parse("2027-01-01T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Tokyo");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
