package dev.bored.gateway.filter;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

class StripInboundTokensFilterTest {

    private final StripInboundTokensFilter filter = new StripInboundTokensFilter();

    @Test
    void removesBothTokenHeadersButKeepsTheRest() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/api/v1/profiles/1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer forged")
                .header("X-Forwarded-Authorization", "Bearer forged")
                .header("Accept", "application/json"));
        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();

        filter.filter(exchange, next -> {
            seen.set(next);
            return Mono.empty();
        }).block();

        HttpHeaders headers = seen.get().getRequest().getHeaders();
        assertThat(headers).doesNotContainKeys(HttpHeaders.AUTHORIZATION, "X-Forwarded-Authorization");
        assertThat(headers.getFirst("Accept")).isEqualTo("application/json");
    }

    @Test
    void leavesRequestsWithoutTokensUntouched() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/session"));
        AtomicReference<ServerWebExchange> seen = new AtomicReference<>();

        filter.filter(exchange, next -> {
            seen.set(next);
            return Mono.empty();
        }).block();

        assertThat(seen.get()).isSameAs(exchange);
    }
}
