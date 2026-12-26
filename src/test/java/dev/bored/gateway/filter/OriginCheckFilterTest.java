package dev.bored.gateway.filter;

import dev.bored.gateway.config.BffProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class OriginCheckFilterTest {

    private static final String APP = "https://boredsoftwaredeveloper.xyz";

    private final AtomicInteger passed = new AtomicInteger();
    private final WebFilterChain chain = exchange -> {
        passed.incrementAndGet();
        return Mono.empty();
    };
    private final OriginCheckFilter filter = new OriginCheckFilter(new BffProperties(
            "https://auth.example", "bored-web", "secret", APP + "/some/path", "https://api.example",
            "__Host-XSRF-TOKEN", new BffProperties.RateLimit(20), new BffProperties.GuestRateLimit(120, 600)));

    @Test
    void readRequestsAreNeverChecked() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/session").header("Origin", "https://evil.example"));

        filter.filter(exchange, chain).block();

        assertThat(passed).hasValue(1);
    }

    @Test
    void writesFromTheAppAreAllowed() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/logout").header("Origin", APP));

        filter.filter(exchange, chain).block();

        assertThat(passed).hasValue(1);
    }

    @Test
    void writesFromAnotherOriginAreRefused() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/logout").header("Origin", "https://evil.example"));

        filter.filter(exchange, chain).block();

        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(passed).hasValue(0);
    }

    @Test
    void withoutOriginTheFetchMetadataDecides() {
        assertThat(statusWithFetchSite("cross-site")).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(statusWithFetchSite("same-site")).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(statusWithFetchSite("same-origin")).isNull();
        assertThat(statusWithFetchSite("none")).isNull();
        assertThat(statusWithFetchSite(null)).isNull();
    }

    private HttpStatus statusWithFetchSite(String site) {
        MockServerHttpRequest.BodyBuilder request = MockServerHttpRequest.post("/logout");
        if (site != null) {
            request.header("Sec-Fetch-Site", site);
        }
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, chain).block();
        return (HttpStatus) exchange.getResponse().getStatusCode();
    }
}
