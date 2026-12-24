package dev.bored.gateway.filter;

import dev.bored.gateway.config.BffProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Per-caller limit on the endpoints that start or finish a sign-in and on logout, so they cannot be used to flood the
 * auth service or the session store. In-memory sliding window per instance (the proxied API calls need a session and a
 * CSRF token, so they are not limited here). Memory is bounded by dropping the least recently used callers.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@Component
public class SignInRateLimitFilter implements WebFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(SignInRateLimitFilter.class);
    static final int MAX_CALLERS = 10_000;
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final int limit;
    private final Clock clock;
    private final Map<String, Deque<Instant>> hits = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Deque<Instant>> eldest) {
            return size() > MAX_CALLERS;
        }
    };

    @Autowired
    public SignInRateLimitFilter(BffProperties properties) {
        this(properties.rateLimit().perMinute(), Clock.systemUTC());
    }

    SignInRateLimitFilter(int limit, Clock clock) {
        this.limit = limit;
        this.clock = clock;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!isLimited(exchange)) {
            return chain.filter(exchange);
        }
        long retryAfter = tryAcquire(ClientIp.resolve(exchange.getRequest()));
        if (retryAfter == 0) {
            return chain.filter(exchange);
        }
        log.warn("Rate limit reached for the sign-in endpoints");
        exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(retryAfter));
        return exchange.getResponse().setComplete();
    }

    static boolean isLimited(ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        return path.startsWith("/oauth2/authorization/")
                || path.startsWith("/login/oauth2/code/")
                || (HttpMethod.POST.equals(exchange.getRequest().getMethod()) && path.equals("/logout"));
    }

    /** @return 0 when the hit is allowed, otherwise the seconds to wait */
    private synchronized long tryAcquire(String caller) {
        Instant now = clock.instant();
        Deque<Instant> times = hits.computeIfAbsent(caller, ignored -> new ArrayDeque<>());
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

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 5;
    }
}
