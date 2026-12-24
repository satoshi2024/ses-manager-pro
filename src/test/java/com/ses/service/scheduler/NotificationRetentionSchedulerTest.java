package com.ses.service.scheduler;

import com.ses.mapper.NotificationMapper;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** #1248: 古い既読お知らせの定期削除（保持期間の丸めとバッチ上限）。 */
class NotificationRetentionSchedulerTest {

    private final Clock clock = Clock.fixed(
            Instant.parse("2026-12-24T00:00:00Z"), ZoneId.of("Asia/Tokyo"));

    @Test
    void 保持期間を過ぎた分をバッチで消す() {
        NotificationMapper mapper = mock(NotificationMapper.class);
        when(mapper.purgeReadOlderThan(any(), eq(1000))).thenReturn(1000, 1000, 3);
        var scheduler = new NotificationRetentionScheduler(mapper, clock, 180);

        scheduler.cleanupExpired();

        LocalDateTime expectedCutoff = LocalDateTime.now(clock).minusDays(180);
        verify(mapper, times(3)).purgeReadOlderThan(eq(expectedCutoff), eq(1000));
    }

    @Test
    void 保持期間が短すぎる設定は最短30日に丸める() {
        NotificationMapper mapper = mock(NotificationMapper.class);
        when(mapper.purgeReadOlderThan(any(), eq(1000))).thenReturn(0);
        var scheduler = new NotificationRetentionScheduler(mapper, clock, 1);

        scheduler.cleanupExpired();

        verify(mapper).purgeReadOlderThan(eq(LocalDateTime.now(clock).minusDays(30)), eq(1000));
    }

    @Test
    void 削除が失敗しても例外を外へ出さない() {
        NotificationMapper mapper = mock(NotificationMapper.class);
        when(mapper.purgeReadOlderThan(any(), eq(1000))).thenThrow(new RuntimeException("db down"));
        var scheduler = new NotificationRetentionScheduler(mapper, clock, 180);

        scheduler.cleanupExpired();
    }
}
