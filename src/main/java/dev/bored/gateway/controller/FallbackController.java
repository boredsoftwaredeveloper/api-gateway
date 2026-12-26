package dev.bored.gateway.controller;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cloud.gateway.support.ServerWebExchangeUtils;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.Map;

import static org.springframework.web.bind.annotation.RequestMethod.DELETE;
import static org.springframework.web.bind.annotation.RequestMethod.GET;
import static org.springframework.web.bind.annotation.RequestMethod.PATCH;
import static org.springframework.web.bind.annotation.RequestMethod.POST;
import static org.springframework.web.bind.annotation.RequestMethod.PUT;

/**
 * Fallback controller invoked when a circuit breaker trips.
 * <p>
 * Returns a structured JSON error response so the client receives
 * a meaningful message instead of a raw connection timeout.
 * </p>
 * <p>
 * Every method a route can carry is mapped explicitly: a tripped breaker forwards the request with its
 * original method, so a write would otherwise be answered with 405 (HEAD is answered by the GET mapping).
 * </p>
 *
 * @author Bored Software Developer
 * @since 2026-02-15
 */
@RestController
@RequestMapping("/fallback")
public class FallbackController {

    private static final Logger log = LoggerFactory.getLogger(FallbackController.class);

    /**
     * Fallback for the Profile Service circuit breaker.
     *
     * @param exchange the current server web exchange
     * @return a 503 JSON response indicating the profile service is unavailable
     */
    @RequestMapping(path = "/profile", method = {GET, POST, PUT, PATCH, DELETE})
    public Mono<Map<String, Object>> profileFallback(ServerWebExchange exchange) {
        return buildFallbackResponse("Profile Service is currently unavailable. Please try again later.", exchange);
    }

    /**
     * Fallback for the Regret Stream Service circuit breaker.
     *
     * @param exchange the current server web exchange
     * @return a 503 JSON response indicating the regret stream service is unavailable
     */
    @RequestMapping(path = "/regret", method = {GET, POST, PUT, PATCH, DELETE})
    public Mono<Map<String, Object>> regretFallback(ServerWebExchange exchange) {
        return buildFallbackResponse("Regret Stream Service is currently unavailable. Please try again later.", exchange);
    }

    /**
     * Fallback for the Labs Service circuit breaker.
     *
     * @param exchange the current server web exchange
     * @return a 503 JSON response indicating the labs service is unavailable
     */
    @RequestMapping(path = "/labs", method = {GET, POST, PUT, PATCH, DELETE})
    public Mono<Map<String, Object>> labsFallback(ServerWebExchange exchange) {
        return buildFallbackResponse("Labs Service is currently unavailable. Please try again later.", exchange);
    }

    private Mono<Map<String, Object>> buildFallbackResponse(String message, ServerWebExchange exchange) {
        // The circuit breaker swallows the exception that caused the fallback; without this line it is never seen.
        Throwable cause = exchange.getAttribute(ServerWebExchangeUtils.CIRCUITBREAKER_EXECUTION_EXCEPTION_ATTR);
        log.warn("Fallback for {} (request {}) after {}", exchange.getRequest().getPath().value(),
                exchange.getRequest().getId(), cause == null ? "an open circuit" : cause.toString());
        exchange.getResponse().setStatusCode(HttpStatus.SERVICE_UNAVAILABLE);
        return Mono.just(Map.of(
                "status", 503,
                "error", "SERVICE_UNAVAILABLE",
                "message", message,
                "timestamp", Instant.now().toString(),
                "path", exchange.getRequest().getPath().value()
        ));
    }
}
