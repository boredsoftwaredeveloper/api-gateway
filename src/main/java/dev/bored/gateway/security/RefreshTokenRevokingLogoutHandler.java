package dev.bored.gateway.security;

import dev.bored.gateway.config.BffProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.web.server.ServerOAuth2AuthorizedClientRepository;
import org.springframework.security.web.server.WebFilterExchange;
import org.springframework.security.web.server.authentication.logout.ServerLogoutHandler;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/**
 * On logout, tells the auth service to revoke the session's refresh token (RFC 7009) before the session is dropped,
 * so the token cannot be used again even if it was somehow copied. Best effort: a failure is logged and logout
 * continues, because the session is destroyed either way.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
public class RefreshTokenRevokingLogoutHandler implements ServerLogoutHandler {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenRevokingLogoutHandler.class);
    private static final Duration TIMEOUT = Duration.ofSeconds(3);

    private final ServerOAuth2AuthorizedClientRepository authorizedClients;
    private final WebClient webClient;
    private final BffProperties properties;

    public RefreshTokenRevokingLogoutHandler(ServerOAuth2AuthorizedClientRepository authorizedClients, WebClient webClient,
                                             BffProperties properties) {
        this.authorizedClients = authorizedClients;
        this.webClient = webClient;
        this.properties = properties;
    }

    @Override
    public Mono<Void> logout(WebFilterExchange exchange, Authentication authentication) {
        return authorizedClients.loadAuthorizedClient(BffProperties.REGISTRATION_ID, authentication, exchange.getExchange())
                .filter(client -> client.getRefreshToken() != null)
                .flatMap(client -> revoke(client.getRefreshToken().getTokenValue()))
                .onErrorResume(error -> {
                    log.warn("Could not revoke the refresh token on logout ({})", error.getClass().getSimpleName());
                    return Mono.empty();
                })
                .then();
    }

    /** RFC 6749 §2.3.1: the id and secret are form-encoded before they go into the Basic header (Spring's own client does the same). */
    private static String formEncode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private Mono<Void> revoke(String refreshToken) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("token", refreshToken);
        form.add("token_type_hint", "refresh_token");
        return webClient.post()
                .uri(properties.issuer() + "/oauth2/revoke")
                .headers(headers -> headers.setBasicAuth(formEncode(properties.clientId()), formEncode(properties.clientSecret())))
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .header(HttpHeaders.ACCEPT, MediaType.APPLICATION_JSON_VALUE)
                .body(BodyInserters.fromFormData(form))
                .retrieve()
                .toBodilessEntity()
                .timeout(TIMEOUT)
                .then();
    }
}
