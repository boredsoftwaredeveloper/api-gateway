package dev.bored.gateway.web;

import dev.bored.common.util.StringUtils;
import dev.bored.gateway.config.WarmupProperties;
import dev.bored.gateway.filter.CloudRunAuthFilter;
import dev.bored.gateway.filter.StripInboundTokensFilter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.util.UriComponentsBuilder;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.net.URI;

/**
 * Keeps the services awake from one place. The one Cloud Scheduler job calls {@code GET /warmup}; the gateway then calls
 * {@code /actuator/health} on every service in {@code bored.warmup.targets}, all at once, so a service that scaled to
 * zero starts before a visitor needs it.
 * <p>
 * The answer is sent only after every call has finished (or timed out): Cloud Run takes the CPU away as soon as the
 * response is sent, so work left running behind it would stall. The answer is always an empty 204. A service that is
 * down or slow is logged and never stops the others.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@RestController
@EnableConfigurationProperties(WarmupProperties.class)
public class WarmupController {

    private static final Logger log = LoggerFactory.getLogger(WarmupController.class);

    private final WebClient client = WebClient.create();
    private final WarmupProperties properties;
    private final CloudRunAuthFilter auth;

    public WarmupController(WarmupProperties properties, CloudRunAuthFilter auth) {
        this.properties = properties;
        this.auth = auth;
    }

    @GetMapping("/warmup")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> warmup() {
        return Flux.fromIterable(properties.targets()).flatMap(this::wake).then();
    }

    private Mono<Void> wake(String baseUrl) {
        return Mono.defer(() -> {
                    URI health = UriComponentsBuilder.fromUriString(baseUrl).path("/actuator/health").build().toUri();
                    return auth.idTokenFor(health).defaultIfEmpty("").flatMap(token -> call(health, token));
                })
                .timeout(properties.timeout())
                .doOnNext(status -> log.info("Warm-up of {} answered {}", baseUrl, status.value()))
                .onErrorResume(error -> {
                    log.warn("Warm-up of {} failed: {}", baseUrl, error.getClass().getSimpleName());
                    return Mono.empty();
                })
                .then();
    }

    private Mono<HttpStatusCode> call(URI health, String idToken) {
        return client.get().uri(health)
                .headers(headers -> {
                    // As on proxied calls (CloudRunAuthFilter): without it the service reads the Google token as a user token.
                    headers.set(StripInboundTokensFilter.FORWARDED_AUTHORIZATION, "");
                    if (StringUtils.isNotBlank(idToken)) {
                        headers.setBearerAuth(idToken);
                    }
                })
                .exchangeToMono(response -> response.releaseBody().thenReturn(response.statusCode()));
    }
}
