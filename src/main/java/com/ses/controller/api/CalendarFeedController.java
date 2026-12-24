package com.ses.controller.api;

import com.ses.service.interview.CalendarConnectionService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 購読用URL（#1256 段階1）。認証なしはこのpath1本だけ。
 * token不一致・停止・無効利用者は同じ404。tokenはlogに出さない。
 */
@RestController
@RequiredArgsConstructor
public class CalendarFeedController {

    private static final int MAX_PER_MINUTE = 60;
    /** 記録用Mapの上限。超えたら期限切れ（前の分）の記録を掃除し、それでも満杯なら古い順に捨てる。 */
    static final int MAX_TRACKED_ADDRESSES = 10_000;
    private final FeedRateLimiter rateLimiter = new FeedRateLimiter(MAX_PER_MINUTE, MAX_TRACKED_ADDRESSES);

    private final CalendarConnectionService calendarService;

    @GetMapping("/calendar/feed/{token}.ics")
    public ResponseEntity<String> feed(@PathVariable String token, HttpServletRequest request) {
        if (!rateLimiter.allow(request.getRemoteAddr(), System.currentTimeMillis() / 60_000L)) {
            return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
                    .header(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue())
                    .build();
        }
        String body = calendarService.feed(token);
        if (body == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .header(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue())
                    .build();
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CACHE_CONTROL, CacheControl.noStore().getHeaderValue())
                .contentType(MediaType.parseMediaType("text/calendar; charset=UTF-8"))
                .body(body);
    }

    /**
     * 送信元ごとの分単位の回数制限。記録は上限件数までしか持たず、増え続けない。
     * 上限に達したら前の分の記録を掃除し、それでも満杯なら最も古い分の記録から捨てる
     * （捨てられた送信元は次の要求で数え直しになるが、Mapが無制限に育つことはない）。
     */
    static final class FeedRateLimiter {

        private record Bucket(long minute, int count) {
        }

        private final int maxPerMinute;
        private final int maxTracked;
        private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

        FeedRateLimiter(int maxPerMinute, int maxTracked) {
            this.maxPerMinute = maxPerMinute;
            this.maxTracked = maxTracked;
        }

        synchronized boolean allow(String remoteAddr, long minute) {
            String key = remoteAddr == null ? "unknown" : remoteAddr;
            Bucket current = buckets.get(key);
            if (current == null || current.minute() != minute) {
                if (current == null && buckets.size() >= maxTracked) {
                    evict(minute);
                }
                buckets.put(key, new Bucket(minute, 1));
                return 1 <= maxPerMinute;
            }
            int count = current.count() + 1;
            buckets.put(key, new Bucket(minute, count));
            return count <= maxPerMinute;
        }

        private void evict(long minute) {
            buckets.entrySet().removeIf(entry -> entry.getValue().minute() < minute);
            while (buckets.size() >= maxTracked) {
                String oldest = null;
                long oldestMinute = Long.MAX_VALUE;
                for (Map.Entry<String, Bucket> entry : buckets.entrySet()) {
                    if (entry.getValue().minute() < oldestMinute) {
                        oldestMinute = entry.getValue().minute();
                        oldest = entry.getKey();
                    }
                }
                if (oldest == null) {
                    break;
                }
                buckets.remove(oldest);
            }
        }

        int trackedCount() {
            return buckets.size();
        }
    }
}
