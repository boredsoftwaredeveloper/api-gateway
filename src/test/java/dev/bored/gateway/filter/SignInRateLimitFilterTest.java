package dev.bored.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class SignInRateLimitFilterTest {

    private final AtomicInteger passed = new AtomicInteger();
    private final WebFilterChain chain = exchange -> {
        passed.incrementAndGet();
        return Mono.empty();
    };

    @Test
    void blocksTheCallerOverTheLimitAndSaysWhenToRetry() {
        SignInRateLimitFilter filter = new SignInRateLimitFilter(2, Clock.systemUTC());

        assertThat(hit(filter, "/oauth2/authorization/bored", "1.1.1.1").getResponse().getStatusCode()).isNull();
        assertThat(hit(filter, "/login/oauth2/code/bored", "1.1.1.1").getResponse().getStatusCode()).isNull();
        ServerWebExchange blocked = hit(filter, "/oauth2/authorization/bored", "1.1.1.1");

        assertThat(blocked.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(blocked.getResponse().getHeaders().getFirst("Retry-After")).isNotNull();
        assertThat(passed).hasValue(2);
        assertThat(hit(filter, "/oauth2/authorization/bored", "2.2.2.2").getResponse().getStatusCode()).isNull();
    }

    @Test
    void allowsAgainOnceTheWindowHasPassed() {
        MutableClock clock = new MutableClock();
        SignInRateLimitFilter filter = new SignInRateLimitFilter(1, clock);

        hit(filter, "/oauth2/authorization/bored", "1.1.1.1");
        assertThat(hit(filter, "/oauth2/authorization/bored", "1.1.1.1").getResponse().getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        clock.advance(Duration.ofSeconds(61));

        assertThat(hit(filter, "/oauth2/authorization/bored", "1.1.1.1").getResponse().getStatusCode()).isNull();
    }

    @Test
    void onlyTheSignInEndpointsAndLogoutAreLimited() {
        SignInRateLimitFilter filter = new SignInRateLimitFilter(1, Clock.systemUTC());

        for (int i = 0; i < 3; i++) {
            assertThat(hit(filter, "/api/v1/profiles/1", "1.1.1.1").getResponse().getStatusCode()).isNull();
            assertThat(hit(filter, "/session", "1.1.1.1").getResponse().getStatusCode()).isNull();
        }
        MockServerWebExchange logout = MockServerWebExchange.from(
                MockServerHttpRequest.post("/logout").header("X-Forwarded-For", "9.9.9.9"));
        filter.filter(logout, chain).block();
        MockServerWebExchange secondLogout = MockServerWebExchange.from(
                MockServerHttpRequest.post("/logout").header("X-Forwarded-For", "9.9.9.9"));
        filter.filter(secondLogout, chain).block();

        assertThat(secondLogout.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void escapedSpellingsAreLimitedLikeThePlainPaths() {
        for (var call : List.of(
                Map.entry(HttpMethod.GET, "/oauth2/%61uthorization/bored"),
                Map.entry(HttpMethod.GET, "/login/oauth2/%63ode/bored"),
                Map.entry(HttpMethod.POST, "/%6cogout"))) {
            SignInRateLimitFilter filter = new SignInRateLimitFilter(1, Clock.systemUTC());

            assertThat(hitEscaped(filter, call.getKey(), call.getValue()).getResponse().getStatusCode())
                    .as("first call to " + call.getValue()).isNull();
            assertThat(hitEscaped(filter, call.getKey(), call.getValue()).getResponse().getStatusCode())
                    .as("second call to " + call.getValue()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        }
    }

    @Test
    void forgetsTheLeastRecentCallersInsteadOfGrowingForever() {
        SignInRateLimitFilter filter = new SignInRateLimitFilter(1, Clock.systemUTC());
        hit(filter, "/oauth2/authorization/bored", "first");

        for (int i = 0; i < SignInRateLimitFilter.MAX_CALLERS; i++) {
            hit(filter, "/oauth2/authorization/bored", "caller-" + i);
        }

        assertThat(hit(filter, "/oauth2/authorization/bored", "first").getResponse().getStatusCode()).isNull();
    }

    private MockServerWebExchange hit(SignInRateLimitFilter filter, String path, String ip) {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get(path).header("X-Forwarded-For", ip));
        filter.filter(exchange, chain).block();
        return exchange;
    }

    // Built from a URI: the get(String) template form would encode the % again and test another path.
    private MockServerWebExchange hitEscaped(SignInRateLimitFilter filter, HttpMethod method, String escapedPath) {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.method(method, URI.create(escapedPath)).header("X-Forwarded-For", "1.1.1.1"));
        filter.filter(exchange, chain).block();
        return exchange;
    }

    private static final class MutableClock extends Clock {
        private Instant now = Instant.parse("2026-01-01T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
