package dev.bored.gateway.config;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;
import org.springframework.validation.annotation.Validated;

/**
 * Settings of the gateway's role as the OAuth2 client (backend-for-frontend) of the auth service.
 *
 * @param issuer         public base URL of the auth service (the {@code iss} of its tokens)
 * @param clientId       id of the registered {@code bored-web} client
 * @param clientSecret   secret of that client; comes from Secret Manager, never from the repository
 * @param frontendUrl    base URL of the Angular app: the only place the browser is ever redirected to after sign-in
 * @param gatewayBaseUrl public base URL of this gateway; the OAuth2 redirect URI is derived from it explicitly
 *                       instead of from forwarded headers
 * @param csrfCookieName name of the CSRF cookie; keep the {@code __Host-} prefix except for plain-http local runs
 * @param rateLimit      per-caller limits on the sign-in, callback and logout endpoints
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@Validated
@ConfigurationProperties(prefix = "bored.bff")
public record BffProperties(
        @NotBlank String issuer,
        @NotBlank @DefaultValue("bored-web") String clientId,
        @NotBlank String clientSecret,
        @NotBlank String frontendUrl,
        @NotBlank String gatewayBaseUrl,
        @NotBlank @DefaultValue("__Host-XSRF-TOKEN") String csrfCookieName,
        @DefaultValue RateLimit rateLimit) {

    public static final String REGISTRATION_ID = "bored";

    /**
     * @param perMinute requests per caller per minute to each limited endpoint
     */
    public record RateLimit(@DefaultValue("20") int perMinute) {
    }

    public String redirectUri() {
        return gatewayBaseUrl + "/login/oauth2/code/" + REGISTRATION_ID;
    }
}
