package com.ses.controller.api;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 購読URLの回数制限の記録用Mapが上限を超えて増え続けないこと（低）。 */
class CalendarFeedRateLimiterTest {

    @Test
    void 分ごとの上限を超えると拒み次の分で数え直す() {
        CalendarFeedController.FeedRateLimiter limiter =
                new CalendarFeedController.FeedRateLimiter(3, 100);
        assertTrue(limiter.allow("10.0.0.1", 100L));
        assertTrue(limiter.allow("10.0.0.1", 100L));
        assertTrue(limiter.allow("10.0.0.1", 100L));
        assertFalse(limiter.allow("10.0.0.1", 100L));
        assertTrue(limiter.allow("10.0.0.1", 101L));
        assertTrue(limiter.allow(null, 101L));
    }

    @Test
    void 記録は上限件数を超えず期限切れから掃除される() {
        CalendarFeedController.FeedRateLimiter limiter =
                new CalendarFeedController.FeedRateLimiter(60, 5);
        for (int i = 0; i < 50; i++) {
            limiter.allow("10.0.1." + i, 100L);
        }
        assertEquals(5, limiter.trackedCount());
        // 次の分では前の分の記録が掃除され、新しい送信元を記録できる
        limiter.allow("10.0.2.1", 101L);
        assertTrue(limiter.trackedCount() <= 5);
    }
}
