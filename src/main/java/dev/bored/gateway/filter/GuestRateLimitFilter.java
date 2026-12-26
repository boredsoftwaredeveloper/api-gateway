package dev.bored.gateway.filter;

import dev.bored.common.exception.ErrorResponse;
import dev.bored.common.util.JsonUtils;
import dev.bored.gateway.config.BffProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Clock;

/**
 * Limits the anonymous calculators of Hisab Barabar ({@code POST /api/v1/expenses/guest/**}) per caller address and in
 * total for the instance, so that nobody can use them to wake labs-service over and over. Both limits are in-memory
 * sliding windows (see {@link SlidingWindowLimiter}). A call over a limit is refused with 429, {@code Retry-After} and
 * the common-lib error body, and never reaches labs-service. The filter runs before the origin check and Spring
 * Security, so a flood is refused cheaply whatever it carries. Neither the caller's address nor the body is logged.
 *
 * @author Bored Software Developer
 * @since 2026-12-25
 */
@Component
public class GuestRateLimitFilter implements WebFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(GuestRateLimitFilter.class);
    // The same path as the security rule and the route that make these calls public.
    private static final PathPattern GUEST_CALLS = PathPatternParser.defaultInstance.parse("/api/v1/expenses/guest/**");
    private static final String INSTANCE_KEY = "instance";
    private static final String MESSAGE = "Too many requests. Try again shortly.";

    private final SlidingWindowLimiter perAddress;
    private final SlidingWindowLimiter perInstance;
    private final String appOrigin;

    public GuestRateLimitFilter(BffProperties properties) {
        this.perAddress = new SlidingWindowLimiter(properties.guestRateLimit().perMinute(), Clock.systemUTC());
        this.perInstance = new SlidingWindowLimiter(properties.guestRateLimit().globalPerMinute(), Clock.systemUTC());
        URI frontend = URI.create(properties.frontendUrl());
        this.appOrigin = frontend.getScheme() + "://" + frontend.getAuthority();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        if (!isGuestCall(request)) {
            return chain.filter(exchange);
        }
        // The address goes first, so a caller already over its own limit does not use up the budget of the instance.
        long retryAfter = perAddress.tryAcquire(ClientIp.resolve(request));
        if (retryAfter == 0) {
            retryAfter = perInstance.tryAcquire(INSTANCE_KEY);
        }
        if (retryAfter == 0) {
            return chain.filter(exchange);
        }
        log.warn("Rate limit reached for the guest calculators");
        return refuse(exchange, retryAfter);
    }

    private static boolean isGuestCall(ServerHttpRequest request) {
        return HttpMethod.POST.equals(request.getMethod()) && GUEST_CALLS.matches(request.getPath().pathWithinApplication());
    }

    private Mono<Void> refuse(ServerWebExchange exchange, long retryAfter) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(HttpStatus.TOO_MANY_REQUESTS);
        HttpHeaders headers = response.getHeaders();
        headers.set(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
        headers.setContentType(MediaType.APPLICATION_JSON);
        // Written before the CORS filter of Spring Security has run, so the app only gets to read the status and
        // Retry-After if they are allowed here. The origin rule is the one of OriginCheckFilter.
        if (appOrigin.equalsIgnoreCase(exchange.getRequest().getHeaders().getOrigin())) {
            headers.set(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, appOrigin);
            headers.set(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS, "true");
            headers.set(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, HttpHeaders.RETRY_AFTER);
            headers.add(HttpHeaders.VARY, HttpHeaders.ORIGIN);
        }
        String body = JsonUtils.toJson(ErrorResponse.of(HttpStatus.TOO_MANY_REQUESTS.value(),
                HttpStatus.TOO_MANY_REQUESTS.getReasonPhrase(), MESSAGE, exchange.getRequest().getPath().value()));
        return response.writeWith(Mono.just(response.bufferFactory().wrap(body.getBytes(StandardCharsets.UTF_8))));
    }

    @Override
    public int getOrder() {
        // After the sign-in limiter, before the origin check and Spring Security (WebFilterChainProxy runs at -100).
        return Ordered.HIGHEST_PRECEDENCE + 6;
    }
}
