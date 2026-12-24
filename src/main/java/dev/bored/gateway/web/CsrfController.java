package dev.bored.gateway.web;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * Hands the CSRF token to the Angular app and, by subscribing to it, makes Spring Security write the matching
 * {@code HttpOnly} cookie. JavaScript never reads that cookie; it sends this value back in the header named here.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@RestController
public class CsrfController {

    /**
     * @param headerName    request header that carries the token
     * @param parameterName form field name (unused by the SPA, returned for completeness)
     * @param token         the token value
     */
    public record CsrfTokenResponse(String headerName, String parameterName, String token) {
    }

    @GetMapping("/csrf")
    public Mono<ResponseEntity<CsrfTokenResponse>> csrf(ServerWebExchange exchange) {
        Mono<CsrfToken> token = exchange.getAttribute(CsrfToken.class.getName());
        if (token == null) {
            return Mono.just(ResponseEntity.internalServerError().build());
        }
        return token.map(value -> ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(new CsrfTokenResponse(value.getHeaderName(), value.getParameterName(), value.getToken())));
    }
}
