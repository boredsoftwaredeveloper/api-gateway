package dev.bored.gateway.web;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

/**
 * Tells the Angular app who is signed in, as the signed ID token the auth service issued (a JWT). The app decodes it
 * for display only. Nothing about the user ever travels as a JSON object, and the access and refresh tokens never leave
 * the gateway. When nobody is signed in the answer is 204 No Content: that is a normal state for a visitor, not an
 * error, so the browser console stays clean.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@RestController
public class SessionController {

    public static final MediaType APPLICATION_JWT = MediaType.parseMediaType("application/jwt");

    @GetMapping(value = "/session", produces = "application/jwt")
    public Mono<ResponseEntity<String>> session(@AuthenticationPrincipal OidcUser user) {
        if (user == null) {
            return Mono.just(ResponseEntity.noContent().cacheControl(CacheControl.noStore()).build());
        }
        return Mono.just(ResponseEntity.ok()
                .contentType(APPLICATION_JWT)
                .cacheControl(CacheControl.noStore())
                .body(user.getIdToken().getTokenValue()));
    }
}
