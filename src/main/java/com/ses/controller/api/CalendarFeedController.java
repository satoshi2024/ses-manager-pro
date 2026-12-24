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
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 購読用URL（#1256 段階1）。認証なしはこのpath1本だけ。
 * token不一致・停止・無効利用者は同じ404。tokenはlogに出さない。
 */
@RestController
@RequiredArgsConstructor
public class CalendarFeedController {

    private static final int MAX_PER_MINUTE = 60;
    private final Map<String, long[]> buckets = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();

    private final CalendarConnectionService calendarService;

    @GetMapping("/calendar/feed/{token}.ics")
    public ResponseEntity<String> feed(@PathVariable String token, HttpServletRequest request) {
        if (!allow(request.getRemoteAddr())) {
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

    private boolean allow(String remoteAddr) {
        String key = remoteAddr == null ? "unknown" : remoteAddr;
        long minute = System.currentTimeMillis() / 60_000L;
        long[] window = buckets.computeIfAbsent(key, k -> new long[]{minute});
        synchronized (window) {
            if (window[0] != minute) {
                window[0] = minute;
                counts.put(key, new AtomicInteger(0));
            }
        }
        return counts.computeIfAbsent(key, k -> new AtomicInteger(0)).incrementAndGet() <= MAX_PER_MINUTE;
    }
}
