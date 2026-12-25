package dev.bored.gateway.filter;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * In-memory sliding-window limiter: at most {@code limit} hits per key in any window of one minute. Shared by the
 * rate-limit filters. The state lives in one instance and is lost on restart, so with several instances the real
 * ceiling is the limit times the number of instances. Memory is bounded by dropping the least recently used keys.
 *
 * @author Bored Software Developer
 * @since 2026-12-25
 */
final class SlidingWindowLimiter {

    static final int MAX_KEYS = 10_000;
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final int limit;
    private final Clock clock;
    private final Map<String, Deque<Instant>> hits = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
            return size() > MAX_KEYS;
        }
    };

    SlidingWindowLimiter(int limit, Clock clock) {
        this.limit = limit;
        this.clock = clock;
    }

    /** @return 0 when the hit is allowed, otherwise the seconds to wait */
    synchronized long tryAcquire(String key) {
        Instant now = clock.instant();
        Deque<Instant> times = hits.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        Instant cutoff = now.minus(WINDOW);
        while (!times.isEmpty() && !times.peekFirst().isAfter(cutoff)) {
            times.pollFirst();
        }
        if (times.size() >= limit) {
            return Math.max(1, Duration.between(now, times.peekFirst().plus(WINDOW)).toSeconds());
        }
        times.addLast(now);
        return 0;
    }
}
