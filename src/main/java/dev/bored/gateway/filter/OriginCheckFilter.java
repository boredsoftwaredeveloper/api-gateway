package dev.bored.gateway.filter;

import dev.bored.gateway.config.BffProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.URI;
import java.util.Set;

/**
 * Second line of defence next to the CSRF token: a state-changing browser request must come from the Angular app. A
 * request with an {@code Origin} header is accepted only when it equals the app's origin; without {@code Origin}, a
 * browser-sent {@code Sec-Fetch-Site} other than same-origin/none is refused. Requests with neither header
 * (curl, server-to-server) are left to the CSRF token.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@Component
public class OriginCheckFilter implements WebFilter, Ordered {

    private static final Logger log = LoggerFactory.getLogger(OriginCheckFilter.class);
    private static final Set<HttpMethod> SAFE_METHODS = Set.of(HttpMethod.GET, HttpMethod.HEAD, HttpMethod.OPTIONS, HttpMethod.TRACE);
    private static final Set<String> TRUSTED_FETCH_SITES = Set.of("same-origin", "none");

    private final String allowedOrigin;

    public OriginCheckFilter(BffProperties properties) {
        URI uri = URI.create(properties.frontendUrl());
        this.allowedOrigin = uri.getScheme() + "://" + uri.getAuthority();
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        if (SAFE_METHODS.contains(exchange.getRequest().getMethod()) || isAllowed(exchange)) {
            return chain.filter(exchange);
        }
        log.warn("Refused a state-changing request from a foreign origin");
        exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
        return exchange.getResponse().setComplete();
    }

    private boolean isAllowed(ServerWebExchange exchange) {
        String origin = exchange.getRequest().getHeaders().getOrigin();
        if (origin != null) {
            return allowedOrigin.equalsIgnoreCase(origin);
        }
        String fetchSite = exchange.getRequest().getHeaders().getFirst("Sec-Fetch-Site");
        return fetchSite == null || TRUSTED_FETCH_SITES.contains(fetchSite);
    }

    @Override
    public int getOrder() {
        // After the token stripper, before Spring Security (WebFilterChainProxy runs at -100).
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}
