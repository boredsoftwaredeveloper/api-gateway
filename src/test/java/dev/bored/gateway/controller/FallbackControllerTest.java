package dev.bored.gateway.controller;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.util.stream.Stream;

import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.csrf;

/**
 * Tests for {@link FallbackController}.
 * <p>
 * Verifies that circuit-breaker fallback endpoints return proper
 * 503 responses with structured JSON bodies.
 * </p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class FallbackControllerTest {

    @Autowired
    private WebTestClient webTestClient;

    @Test
    void profileFallback_returns503WithStructuredResponse() {
        webTestClient.get().uri("/fallback/profile")
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.error").isEqualTo("SERVICE_UNAVAILABLE")
                .jsonPath("$.message").isEqualTo("Profile Service is currently unavailable. Please try again later.")
                .jsonPath("$.path").isEqualTo("/fallback/profile")
                .jsonPath("$.timestamp").isNotEmpty();
    }

    @Test
    void regretFallback_returns503WithStructuredResponse() {
        webTestClient.get().uri("/fallback/regret")
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.error").isEqualTo("SERVICE_UNAVAILABLE")
                .jsonPath("$.message").isEqualTo("Regret Stream Service is currently unavailable. Please try again later.")
                .jsonPath("$.path").isEqualTo("/fallback/regret")
                .jsonPath("$.timestamp").isNotEmpty();
    }

    @Test
    void labsFallback_returns503WithStructuredResponse() {
        webTestClient.get().uri("/fallback/labs")
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.error").isEqualTo("SERVICE_UNAVAILABLE")
                .jsonPath("$.message").isEqualTo("Labs Service is currently unavailable. Please try again later.")
                .jsonPath("$.path").isEqualTo("/fallback/labs")
                .jsonPath("$.timestamp").isNotEmpty();
    }

    /** A tripped breaker forwards the request with its original method, so a write needs the fallback too. */
    @ParameterizedTest
    @MethodSource("writes")
    void fallbacksAnswerEveryMethod(String method, String path, String message) {
        webTestClient.mutateWith(csrf()).method(HttpMethod.valueOf(method)).uri(path)
                .exchange()
                .expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.error").isEqualTo("SERVICE_UNAVAILABLE")
                .jsonPath("$.message").isEqualTo(message)
                .jsonPath("$.path").isEqualTo(path)
                .jsonPath("$.timestamp").isNotEmpty();
    }

    private static Stream<Arguments> writes() {
        return Stream.of("POST", "PUT", "PATCH", "DELETE").flatMap(method -> Stream.of(
                Arguments.of(method, "/fallback/profile", "Profile Service is currently unavailable. Please try again later."),
                Arguments.of(method, "/fallback/regret", "Regret Stream Service is currently unavailable. Please try again later."),
                Arguments.of(method, "/fallback/labs", "Labs Service is currently unavailable. Please try again later.")));
    }
}
