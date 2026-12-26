package dev.bored.gateway.config;

import dev.bored.gateway.security.RefreshTokenRevokingLogoutHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.client.oidc.web.server.logout.OidcClientInitiatedServerLogoutSuccessHandler;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.server.DefaultServerOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.server.ServerOAuth2AuthorizationRequestResolver;
import org.springframework.security.oauth2.client.web.server.ServerOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestCustomizers;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.authentication.HttpStatusServerEntryPoint;
import org.springframework.security.web.server.authentication.RedirectServerAuthenticationSuccessHandler;
import org.springframework.security.web.server.authentication.logout.DelegatingServerLogoutHandler;
import org.springframework.security.web.server.authentication.logout.SecurityContextServerLogoutHandler;
import org.springframework.security.web.server.authentication.logout.WebSessionServerLogoutHandler;
import org.springframework.security.web.server.csrf.CookieServerCsrfTokenRepository;
import org.springframework.security.web.server.csrf.ServerCsrfTokenRequestAttributeHandler;
import org.springframework.security.web.server.header.XFrameOptionsServerHttpHeadersWriter;
import org.springframework.security.web.server.util.matcher.ServerWebExchangeMatchers;
import org.springframework.web.reactive.function.client.WebClient;

import java.net.URI;
import java.time.Duration;

/**
 * The gateway as backend-for-frontend (BFF) of the auth service.
 * <ul>
 *   <li>The browser starts a sign-in by navigating to {@code /oauth2/authorization/bored}; the gateway runs the
 *       authorization-code flow with PKCE and the client secret, keeps the tokens in the server-side session, and
 *       redirects to the (fixed) frontend URL. The browser only ever holds the {@code HttpOnly} {@code __Host-}
 *       session cookie.</li>
 *   <li>Proxied API calls carry the session's access token to the services (the {@code TokenRelay} default filter).</li>
 *   <li>Unsafe requests need the CSRF token ({@code GET /csrf}) and an allowed origin.</li>
 *   <li>Logout revokes the refresh token, ends the session and the auth-service session.</li>
 * </ul>
 * CORS comes from common-lib.
 *
 * @author Bored Software Developer
 * @since 2026-02-15
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(SecurityConfig.class);

    /** Only the error code is logged: the exception message can echo parts of the callback request. */
    private static String describe(AuthenticationException exception) {
        if (exception instanceof OAuth2AuthenticationException oauth2) {
            return oauth2.getError().getErrorCode();
        }
        return exception.getClass().getSimpleName();
    }

    @Bean
    @Order(1)
    public SecurityWebFilterChain securityFilterChain(ServerHttpSecurity http,
                                                      BffProperties properties,
                                                      ReactiveClientRegistrationRepository registrations,
                                                      ServerOAuth2AuthorizedClientRepository authorizedClients) {
        URI loginFailure = URI.create(properties.frontendUrl() + "/login?error=sso");
        return http
                .cors(Customizer.withDefaults())
                .csrf(csrf -> csrf
                        .csrfTokenRepository(csrfRepository(properties))
                        .csrfTokenRequestHandler(new ServerCsrfTokenRequestAttributeHandler()))
                .headers(SecurityConfig::applySecurityHeaders)
                // XHR callers must get a plain 401, never an HTML redirect: signing in is an explicit navigation.
                .exceptionHandling(handling -> handling.authenticationEntryPoint(new HttpStatusServerEntryPoint(HttpStatus.UNAUTHORIZED)))
                .authorizeExchange(exchange -> exchange
                        // Hisab Barabar is private to the signed-in owner, reads included, except the two anonymous calculators.
                        // These two rules must stay ahead of the public GET rule below: the first match wins.
                        .pathMatchers(HttpMethod.POST, "/api/v1/expenses/guest/**").permitAll()
                        .pathMatchers("/api/v1/expenses/**").authenticated()
                        .pathMatchers(HttpMethod.GET, "/api/**").permitAll()
                        .pathMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info").permitAll()
                        .pathMatchers("/fallback/**", "/csrf").permitAll()
                        // Called by the Cloud Scheduler job (WarmupController); it sends nothing back.
                        .pathMatchers(HttpMethod.GET, "/warmup").permitAll()
                        .pathMatchers("/oauth2/authorization/**", "/login/oauth2/code/**").permitAll()
                        // Nobody signed in is an answer (204 from SessionController), not an error.
                        .pathMatchers(HttpMethod.GET, "/session").permitAll()
                        .pathMatchers(HttpMethod.POST, "/api/**").authenticated()
                        .pathMatchers(HttpMethod.PUT, "/api/**").authenticated()
                        .pathMatchers(HttpMethod.DELETE, "/api/**").authenticated()
                        .pathMatchers(HttpMethod.POST, "/logout").authenticated()
                        .anyExchange().denyAll())
                .oauth2Login(login -> login
                        .authorizationRequestResolver(authorizationRequestResolver(registrations))
                        // Always the configured frontend: there is no redirect parameter that could be tampered with.
                        .authenticationSuccessHandler(new RedirectServerAuthenticationSuccessHandler(properties.frontendUrl()))
                        .authenticationFailureHandler((webFilterExchange, exception) -> {
                            log.warn("Sign-in failed: {}", describe(exception));
                            var response = webFilterExchange.getExchange().getResponse();
                            response.setStatusCode(HttpStatus.FOUND);
                            response.getHeaders().setLocation(loginFailure);
                            return response.setComplete();
                        }))
                .logout(logout -> logout
                        .requiresLogout(ServerWebExchangeMatchers.pathMatchers(HttpMethod.POST, "/logout"))
                        .logoutHandler(new DelegatingServerLogoutHandler(
                                new RefreshTokenRevokingLogoutHandler(authorizedClients, WebClient.create(), properties),
                                new SecurityContextServerLogoutHandler(),
                                new WebSessionServerLogoutHandler()))
                        .logoutSuccessHandler(oidcLogoutSuccessHandler(registrations, properties)))
                .build();
    }

    private static CookieServerCsrfTokenRepository csrfRepository(BffProperties properties) {
        CookieServerCsrfTokenRepository repository = new CookieServerCsrfTokenRepository();
        repository.setCookieName(properties.csrfCookieName());
        // Cloud Run terminates TLS, so the app sees http; Secure is forced because a __Host- cookie requires it.
        repository.setCookieCustomizer(cookie -> cookie.secure(true).httpOnly(true).path("/").sameSite("Lax"));
        return repository;
    }

    /** The client is registered with {@code requireProofKey(true)}, so every authorization request must carry PKCE. */
    private static ServerOAuth2AuthorizationRequestResolver authorizationRequestResolver(ReactiveClientRegistrationRepository registrations) {
        DefaultServerOAuth2AuthorizationRequestResolver resolver = new DefaultServerOAuth2AuthorizationRequestResolver(registrations);
        resolver.setAuthorizationRequestCustomizer(OAuth2AuthorizationRequestCustomizers.withPkce());
        return resolver;
    }

    private static OidcClientInitiatedServerLogoutSuccessHandler oidcLogoutSuccessHandler(ReactiveClientRegistrationRepository registrations,
                                                                                         BffProperties properties) {
        OidcClientInitiatedServerLogoutSuccessHandler handler = new OidcClientInitiatedServerLogoutSuccessHandler(registrations);
        handler.setPostLogoutRedirectUri(properties.frontendUrl());
        return handler;
    }

    private static void applySecurityHeaders(ServerHttpSecurity.HeaderSpec headers) {
        headers
                .frameOptions(f -> f.mode(XFrameOptionsServerHttpHeadersWriter.Mode.DENY))
                .contentTypeOptions(Customizer.withDefaults())
                .referrerPolicy(Customizer.withDefaults())
                .hsts(h -> h.includeSubdomains(true).maxAge(Duration.ofDays(365)));
    }
}
