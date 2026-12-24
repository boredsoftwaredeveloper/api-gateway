package dev.bored.gateway.web;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.security.web.server.csrf.DefaultCsrfToken;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import static org.assertj.core.api.Assertions.assertThat;

class CsrfControllerTest {

    private final CsrfController controller = new CsrfController();

    @Test
    void returnsTheTokenAndWhereToSendIt() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/csrf"));
        exchange.getAttributes().put(CsrfToken.class.getName(), Mono.just(new DefaultCsrfToken("X-XSRF-TOKEN", "_csrf", "abc")));

        StepVerifier.create(controller.csrf(exchange)).assertNext(response -> {
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody()).isEqualTo(new CsrfController.CsrfTokenResponse("X-XSRF-TOKEN", "_csrf", "abc"));
        }).verifyComplete();
    }

    @Test
    void failsLoudlyWhenSecurityDidNotProvideAToken() {
        MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.get("/csrf"));

        StepVerifier.create(controller.csrf(exchange))
                .assertNext(response -> assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR))
                .verifyComplete();
    }
}
