package dev.bored.gateway.filter;

import org.springframework.core.Ordered;
import org.springframework.http.HttpHeaders;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Removes any {@code Authorization} or {@code X-Forwarded-Authorization} header the client sent. The only tokens that
 * ever reach the services are the ones the gateway itself relays from the signed-in session, so a caller can never
 * smuggle in a token of their own. Runs before everything else, including Spring Security.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@Component
public class StripInboundTokensFilter implements WebFilter, Ordered {

    public static final String FORWARDED_AUTHORIZATION = "X-Forwarded-Authorization";

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        HttpHeaders headers = exchange.getRequest().getHeaders();
        if (!headers.containsKey(HttpHeaders.AUTHORIZATION) && !headers.containsKey(FORWARDED_AUTHORIZATION)) {
            return chain.filter(exchange);
        }
        return chain.filter(exchange.mutate().request(request -> request.headers(h -> {
            h.remove(HttpHeaders.AUTHORIZATION);
            h.remove(FORWARDED_AUTHORIZATION);
        })).build());
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}
