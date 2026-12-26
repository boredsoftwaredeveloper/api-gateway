package dev.bored.gateway.security;

import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.csrf;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockOidcLogin;

/**
 * Who may reach what through the real filter chain, the sign-in redirect, the cookies, and which headers reach a
 * service. The complete sign-in is covered by {@link BffLoginFlowTest}.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureWebTestClient
class BffSecurityTest {

    private static final String ORIGIN = "http://localhost:4200";
    private static final MockWebServer PROFILE_SERVICE = new MockWebServer();

    static {
        try {
            // Started before the context so the route below can point at it.
            PROFILE_SERVICE.start();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }

    @Autowired
    private WebTestClient autoConfiguredClient;

    private WebTestClient client;

    @BeforeEach
    void absoluteUrls() {
        // The auto-configured client is bound to the application context, whose requests carry no scheme or host.
        client = autoConfiguredClient.mutate().baseUrl("http://localhost:8080").build();
    }

    @AfterAll
    static void stopService() throws IOException {
        PROFILE_SERVICE.shutdown();
    }

    @DynamicPropertySource
    static void routeToMockService(DynamicPropertyRegistry registry) {
        // An indexed property replaces the whole routes list, so the route is restated in full.
        registry.add("spring.cloud.gateway.server.webflux.routes[0].id", () -> "profile-service");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].predicates[0]", () -> "Path=/api/v1/profiles/**");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].uri", () -> PROFILE_SERVICE.url("/").toString());
    }

    @Test
    void anonymousSessionRequestGetsNoContentNotAnError() {
        client.get().uri("/session").exchange()
                .expectStatus().isNoContent()
                .expectHeader().doesNotExist(HttpHeaders.LOCATION)
                .expectHeader().cacheControl(CacheControl.noStore());
    }

    @Test
    void sessionReturnsOnlyTheIdTokenAsJwt() {
        client.mutateWith(mockOidcLogin())
                .get().uri("/session").exchange()
                .expectStatus().isOk()
                .expectHeader().contentTypeCompatibleWith("application/jwt")
                .expectHeader().cacheControl(CacheControl.noStore())
                .expectBody(String.class).isEqualTo("id-token");
    }

    @Test
    void csrfEndpointIssuesAHostPrefixedHttpOnlyCookieEvenBehindTlsTermination() {
        var result = client.get().uri("/csrf").exchange()
                .expectStatus().isOk()
                .expectHeader().cacheControl(CacheControl.noStore())
                .expectBody()
                .jsonPath("$.headerName").isEqualTo("X-XSRF-TOKEN")
                .jsonPath("$.token").isNotEmpty()
                .returnResult();
        assertThat(result.getResponseHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .startsWith("__Host-XSRF-TOKEN=")
                .contains("Secure", "HttpOnly", "Path=/", "SameSite=Lax")
                .doesNotContain("Domain");
    }

    @Test
    void signInRedirectsToTheAuthServiceWithPkceAndNoSecret() {
        var response = client.get().uri("/oauth2/authorization/bored").exchange()
                .expectStatus().isFound().returnResult(String.class);
        assertThat(response.getResponseHeaders().getFirst(HttpHeaders.LOCATION))
                .startsWith("http://auth.test/oauth2/authorize?")
                .contains("response_type=code", "client_id=bored-web", "scope=openid",
                        "code_challenge_method=S256", "code_challenge=",
                        "redirect_uri=http://localhost:8080/login/oauth2/code/bored")
                .doesNotContain("client_secret", "test-secret");
        assertThat(response.getResponseHeaders().getFirst(HttpHeaders.SET_COOKIE))
                .startsWith("__Host-SESSION=")
                .contains("Secure", "HttpOnly", "Path=/", "SameSite=Lax")
                .doesNotContain("Domain");
    }

    @Test
    void failedCallbackGoesBackToTheFrontendLoginPage() {
        client.get().uri("/login/oauth2/code/bored?error=access_denied&state=x").exchange()
                .expectStatus().isFound()
                .expectHeader().location(ORIGIN + "/login?error=sso");
    }

    @Test
    void writesNeedACsrfTokenThenASession() {
        client.post().uri("/api/v1/profiles").exchange().expectStatus().isForbidden();
        client.mutateWith(csrf()).post().uri("/api/v1/profiles").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void anyoneMayCallTheWarmupEndpointButOnlyWithGet() {
        client.get().uri("/warmup").exchange().expectStatus().isNoContent().expectBody().isEmpty();
        client.mutateWith(csrf()).post().uri("/warmup").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void anythingNotListedIsDenied() {
        client.get().uri("/v3/api-docs").exchange().expectStatus().isUnauthorized();
        client.get().uri("/actuator/env").exchange().expectStatus().isUnauthorized();
        client.get().uri("/actuator/health").exchange().expectStatus().is2xxSuccessful();
    }

    @Test
    void foreignOriginCannotLogOut() {
        client.mutateWith(mockOidcLogin()).mutateWith(csrf())
                .post().uri("/logout").header(HttpHeaders.ORIGIN, "https://evil.example").exchange()
                .expectStatus().isForbidden();
    }

    @Test
    void tokensSentByTheBrowserNeverReachAService() throws InterruptedException {
        PROFILE_SERVICE.enqueue(new MockResponse().setBody("[]").addHeader("Content-Type", MediaType.APPLICATION_JSON_VALUE));
        client.get().uri("/api/v1/profiles/1")
                .header(HttpHeaders.AUTHORIZATION, "Bearer forged")
                .header("X-Forwarded-Authorization", "Bearer forged")
                .exchange().expectStatus().isOk();
        RecordedRequest request = PROFILE_SERVICE.takeRequest(5, TimeUnit.SECONDS);
        assertThat(request).isNotNull();
        assertThat(request.getHeader(HttpHeaders.AUTHORIZATION)).isNull();
        assertThat(request.getHeader("X-Forwarded-Authorization")).isNull();
    }
}
