package com.ses.config;

import org.slf4j.Logger;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 外から好きなだけ起こせる拒否の log を、種類ごとに1分に1行の WARN（stack なし・利用者名なし）に間引く（ENT-AUTH-E C3）。間の件数は次の行に
 * 出す。
 */
public final class ThinnedWarnings {

    private static final long INTERVAL_NANOS = java.util.concurrent.TimeUnit.MINUTES.toNanos(1);

    private final ConcurrentHashMap<String, State> states = new ConcurrentHashMap<>();

    public void warn(Logger log, String kind, String message) {
        State state = states.computeIfAbsent(kind, key -> new State());
        long count = state.suppressed.incrementAndGet();
        long now = System.nanoTime();
        long last = state.lastNanos.get();
        if ((last == 0 || now - last >= INTERVAL_NANOS) && state.lastNanos.compareAndSet(last, now == 0 ? 1 : now)) {
            state.suppressed.addAndGet(-count);
            log.warn("{}（この1分の件数 {}）", message, count);
        }
    }

    private static final class State {
        private final AtomicLong lastNanos = new AtomicLong();
        private final AtomicLong suppressed = new AtomicLong();
    }
}
