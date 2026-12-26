package dev.bored.gateway.filter;

import dev.bored.gateway.config.BffProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.server.PathContainer;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.time.Clock;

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
    static final int MAX_CALLERS = SlidingWindowLimiter.MAX_KEYS;
    // Matched on the decoded path, like Spring Security and the routes do: /oauth2/%61uthorization/bored is the same call.
    private static final PathPattern AUTHORIZATION = PathPatternParser.defaultInstance.parse("/oauth2/authorization/**");
    private static final PathPattern CALLBACK = PathPatternParser.defaultInstance.parse("/login/oauth2/code/**");
    private static final PathPattern LOGOUT = PathPatternParser.defaultInstance.parse("/logout");

    private final SlidingWindowLimiter limiter;

    @Autowired
    public SignInRateLimitFilter(BffProperties properties) {
        this(properties.rateLimit().perMinute(), Clock.systemUTC());
    }

    SignInRateLimitFilter(int limit, Clock clock) {
        this.limiter = new SlidingWindowLimiter(limit, clock);
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (!isLimited(exchange)) {
            return chain.filter(exchange);
        }
        long retryAfter = limiter.tryAcquire(ClientIp.resolve(exchange.getRequest()));
        if (retryAfter == 0) {
            return chain.filter(exchange);
        }
        log.warn("Rate limit reached for the sign-in endpoints");
        exchange.getResponse().setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        exchange.getResponse().getHeaders().set("Retry-After", String.valueOf(retryAfter));
        return exchange.getResponse().setComplete();
    }

    static boolean isLimited(ServerWebExchange exchange) {
        PathContainer path = exchange.getRequest().getPath().pathWithinApplication();
        return AUTHORIZATION.matches(path)
                || CALLBACK.matches(path)
                || (HttpMethod.POST.equals(exchange.getRequest().getMethod()) && LOGOUT.matches(path));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 5;
    }
}
