package dev.bored.gateway.filter;

import com.jayway.jsonpath.JsonPath;
import dev.bored.gateway.config.BffProperties;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class GuestRateLimitFilterTest {

    private static final String SPLIT = "/api/v1/expenses/guest/split";
    private static final String COMPUTE = "/api/v1/expenses/guest/compute";
    private static final String APP = "https://app.example";

    private final AtomicInteger passed = new AtomicInteger();
    private final WebFilterChain chain = exchange -> {
        passed.incrementAndGet();
        return Mono.empty();
    };

    @Test
    void onlyPostsToTheGuestCalculatorsAreLimited() {
        GuestRateLimitFilter filter = filter(1, 1);

        for (int i = 0; i < 3; i++) {
            for (var other : List.of(
                    request(HttpMethod.GET, SPLIT, "1.1.1.1"), request(HttpMethod.PUT, SPLIT, "1.1.1.1"),
                    request(HttpMethod.DELETE, SPLIT, "1.1.1.1"), request(HttpMethod.POST, "/api/v1/expenses/groups", "1.1.1.1"),
                    request(HttpMethod.POST, "/api/v1/profiles/1", "1.1.1.1"))) {
                assertThat(run(filter, other).getResponse().getStatusCode()).isNull();
            }
        }
        assertThat(passed).hasValue(15);

        assertThat(post(filter, SPLIT, "1.1.1.1").getResponse().getStatusCode()).isNull();
        assertThat(post(filter, COMPUTE, "1.1.1.1").getResponse().getStatusCode())
                .as("both calculators share the budget of the address").isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
    }

    @Test
    void limitsEachAddressAndSaysWhenToRetry() {
        GuestRateLimitFilter filter = filter(2, 100);

        post(filter, SPLIT, "1.1.1.1");
        post(filter, SPLIT, "1.1.1.1");
        MockServerWebExchange refused = post(filter, SPLIT, "1.1.1.1");

        assertThat(refused.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(Long.parseLong(refused.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER))).isBetween(1L, 60L);
        assertThat(passed).hasValue(2);
        assertThat(post(filter, SPLIT, "2.2.2.2").getResponse().getStatusCode()).as("another address").isNull();
    }

    @Test
    void limitsTheInstanceAsAWholeWhateverTheAddress() {
        GuestRateLimitFilter filter = filter(100, 2);

        post(filter, SPLIT, "1.1.1.1");
        post(filter, SPLIT, "2.2.2.2");
        MockServerWebExchange refused = post(filter, SPLIT, "3.3.3.3");

        assertThat(refused.getResponse().getStatusCode()).isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(Long.parseLong(refused.getResponse().getHeaders().getFirst(HttpHeaders.RETRY_AFTER))).isBetween(1L, 60L);
        assertThat(passed).hasValue(2);
    }

    @Test
    void aForgedLeftHandAddressDoesNotChangeTheCaller() {
        GuestRateLimitFilter filter = filter(1, 100);

        post(filter, SPLIT, "1.1.1.1, 9.9.9.9");

        assertThat(post(filter, SPLIT, "2.2.2.2, 9.9.9.9").getResponse().getStatusCode())
                .isEqualTo(HttpStatus.TOO_MANY_REQUESTS);
        assertThat(post(filter, SPLIT, "9.9.9.9, 8.8.8.8").getResponse().getStatusCode()).isNull();
    }

    @Test
    void refusesWithTheErrorBodyOfTheContract() {
        GuestRateLimitFilter filter = filter(1, 100);
        post(filter, COMPUTE, "1.1.1.1");

        Instant before = Instant.now();
        MockServerWebExchange refused = post(filter, COMPUTE, "1.1.1.1");
        Instant after = Instant.now();

        assertThat(refused.getResponse().getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
        String body = refused.getResponse().getBodyAsString().block();
        assertThat(JsonPath.<Integer>read(body, "$.status")).isEqualTo(429);
        assertThat(JsonPath.<String>read(body, "$.error")).isEqualTo("Too Many Requests");
        assertThat(JsonPath.<String>read(body, "$.message")).isEqualTo("Too many requests. Try again shortly.");
        assertThat(JsonPath.<String>read(body, "$.path")).isEqualTo(COMPUTE);
        assertThat(Instant.parse(JsonPath.read(body, "$.timestamp"))).isBetween(before, after);
    }

    @Test
    void letsTheAppReadTheRefusalButNobodyElse() {
        GuestRateLimitFilter filter = filter(1, 100);
        post(filter, SPLIT, "1.1.1.1");

        HttpHeaders fromApp = run(filter, request(HttpMethod.POST, SPLIT, "1.1.1.1").header(HttpHeaders.ORIGIN, APP))
                .getResponse().getHeaders();
        HttpHeaders fromElsewhere = run(filter, request(HttpMethod.POST, SPLIT, "1.1.1.1").header(HttpHeaders.ORIGIN, "https://evil.example"))
                .getResponse().getHeaders();

        assertThat(fromApp.getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isEqualTo(APP);
        assertThat(fromApp.getFirst(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS)).isEqualTo("true");
        assertThat(fromApp.getFirst(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS)).isEqualTo("Retry-After");
        assertThat(fromApp.getVary()).contains("Origin");
        assertThat(fromElsewhere.containsKey(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN)).isFalse();
    }

    private static GuestRateLimitFilter filter(int perAddress, int perInstance) {
        // The app's URL has a path on purpose: only its origin counts.
        return new GuestRateLimitFilter(new BffProperties("https://auth.example", "bored-web", "secret", APP + "/some/path",
                "https://api.example", "__Host-XSRF-TOKEN", new BffProperties.RateLimit(20),
                new BffProperties.GuestRateLimit(perAddress, perInstance)));
    }

    private MockServerWebExchange post(GuestRateLimitFilter filter, String path, String forwardedFor) {
        return run(filter, request(HttpMethod.POST, path, forwardedFor));
    }

    private MockServerWebExchange run(GuestRateLimitFilter filter, MockServerHttpRequest.BaseBuilder<?> request) {
        MockServerWebExchange exchange = MockServerWebExchange.from(request);
        filter.filter(exchange, chain).block();
        return exchange;
    }

    private static MockServerHttpRequest.BodyBuilder request(HttpMethod method, String path, String forwardedFor) {
        return MockServerHttpRequest.method(method, path).header("X-Forwarded-For", forwardedFor);
    }
}
