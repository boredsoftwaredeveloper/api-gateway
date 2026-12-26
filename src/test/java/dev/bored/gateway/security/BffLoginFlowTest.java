package dev.bored.gateway.security;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.jwk.Curve;
import com.nimbusds.jose.jwk.ECKey;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.gen.ECKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.util.UriComponentsBuilder;
import org.springframework.web.util.UriUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A complete sign-in against a fake auth service that signs ES256 tokens like the real one: authorization request,
 * callback, session cookie rotation, relay of the (refreshed) access token to a service, and logout with revocation.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"logging.level.org.springframework.security=TRACE", "logging.level.org.springframework.web.server.session=TRACE",
                "logging.level.org.springframework.web.cors=TRACE", "logging.level.dev.bored=TRACE"})
@AutoConfigureWebTestClient
class BffLoginFlowTest {

    private static final String SESSION_COOKIE = "__Host-SESSION";
    private static final String ORIGIN = "http://localhost:4200";
    private static final String ACCOUNT_ID = "6b0e3f58-3d1f-4d52-bb86-1c1f6c0a9a11";

    private record Seen(String path, String body, String authorization) {
    }

    private static final List<Seen> AUTH_REQUESTS = new CopyOnWriteArrayList<>();
    private static final List<RecordedRequest> SERVICE_REQUESTS = new CopyOnWriteArrayList<>();
    private static final MockWebServer AUTH = new MockWebServer();
    private static final MockWebServer PROFILE_SERVICE = new MockWebServer();
    private static final ECKey KEY = generateKey();
    private static volatile String nonce;

    static {
        AUTH.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                String body = request.getBody().clone().readUtf8();
                AUTH_REQUESTS.add(new Seen(request.getPath(), body, request.getHeader(HttpHeaders.AUTHORIZATION)));
                return switch (request.getPath()) {
                    case "/oauth2/jwks" -> json(new JWKSet(KEY.toPublicJWK()).toString());
                    case "/oauth2/token" -> json(body.contains("grant_type=refresh_token") ? refreshResponse() : codeResponse());
                    default -> new MockResponse();
                };
            }
        });
        PROFILE_SERVICE.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                SERVICE_REQUESTS.add(request);
                return json("[]");
            }
        });
        try {
            AUTH.start();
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
        AUTH_REQUESTS.clear();
        SERVICE_REQUESTS.clear();
    }

    @AfterAll
    static void stopServers() throws IOException {
        AUTH.shutdown();
        PROFILE_SERVICE.shutdown();
    }

    @DynamicPropertySource
    static void wire(DynamicPropertyRegistry registry) {
        registry.add("bored.bff.issuer", BffLoginFlowTest::issuer);
        // As in production: the browser's Cookie header (the session id) is not forwarded to the services.
        registry.add("spring.cloud.gateway.server.webflux.default-filters[0]", () -> "RemoveRequestHeader=Cookie");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].id", () -> "profile-service");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].predicates[0]", () -> "Path=/api/v1/profiles/**");
        registry.add("spring.cloud.gateway.server.webflux.routes[0].uri", () -> PROFILE_SERVICE.url("/").toString());
        // Same shape as production: reads without a token, writes with TokenRelay, both behind the circuit breaker.
        registry.add("spring.cloud.gateway.server.webflux.routes[0].predicates[1]", () -> "Method=GET,HEAD,OPTIONS");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].id", () -> "profile-service-write");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].predicates[0]", () -> "Path=/api/v1/profiles/**");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].predicates[1]", () -> "Method=POST,PUT,PATCH,DELETE");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].uri", () -> PROFILE_SERVICE.url("/").toString());
        registry.add("spring.cloud.gateway.server.webflux.routes[1].filters[0]", () -> "TokenRelay=bored");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].filters[1].name", () -> "CircuitBreaker");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].filters[1].args.name", () -> "profileCircuitBreaker");
        registry.add("spring.cloud.gateway.server.webflux.routes[1].filters[1].args.fallbackUri", () -> "forward:/fallback/profile");
    }

    private record SignIn(String anonymousSession, String session) {
    }

    private SignIn signIn() {
        EntityExchangeResult<byte[]> authorize = client.get().uri("/oauth2/authorization/bored").exchange()
                .expectStatus().isFound().expectBody().returnResult();
        var query = UriComponentsBuilder.fromUriString(authorize.getResponseHeaders().getFirst(HttpHeaders.LOCATION))
                .build().getQueryParams();
        nonce = query.getFirst("nonce");
        String anonymousSession = cookie(authorize, SESSION_COOKIE);

        EntityExchangeResult<byte[]> callback = client.get()
                .uri("/login/oauth2/code/bored?code=code-1&state={state}", UriUtils.decode(query.getFirst("state"), StandardCharsets.UTF_8))
                .cookie(SESSION_COOKIE, anonymousSession)
                .exchange().expectStatus().isFound().expectHeader().location(ORIGIN).expectBody().returnResult();
        return new SignIn(anonymousSession, cookie(callback, SESSION_COOKIE));
    }

    @Test
    void logoutByFormPostLikeTheBrowserDoes() {
        String session = signIn().session();
        EntityExchangeResult<Map> csrf = client.get().uri("/csrf").cookie(SESSION_COOKIE, session)
                .exchange().expectStatus().isOk().expectBody(Map.class).returnResult();

        client.post().uri("/logout")
                .cookie(SESSION_COOKIE, session).cookie("__Host-XSRF-TOKEN", cookie(csrf, "__Host-XSRF-TOKEN"))
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(BodyInserters.fromFormData("_csrf", String.valueOf(csrf.getResponseBody().get("token"))))
                .exchange().expectStatus().isFound()
                .expectHeader().value(HttpHeaders.LOCATION, location -> assertThat(location).startsWith(issuer() + "/connect/logout"));

        assertThat(AUTH_REQUESTS).filteredOn(seen -> "/oauth2/revoke".equals(seen.path()))
                .singleElement().satisfies(seen -> assertThat(seen.body()).contains("token=refresh-1"));
        client.get().uri("/session").cookie(SESSION_COOKIE, session).exchange().expectStatus().isNoContent();
    }

    @Test
    void signInUseAndSignOut() {
        SignIn signIn = signIn();
        String anonymousSession = signIn.anonymousSession();
        String session = signIn.session();
        assertThat(session).as("a new session id is issued at login").isNotEqualTo(anonymousSession);
        client.get().uri("/session").cookie(SESSION_COOKIE, anonymousSession).exchange()
                .expectStatus().isNoContent();

        client.get().uri("/session").cookie(SESSION_COOKIE, session).exchange()
                .expectStatus().isOk()
                .expectBody(String.class).value(token -> assertThat(claim(token, "sub")).isEqualTo(ACCOUNT_ID));

        // Reads are public: they carry no token, whatever the browser sent, and never make the gateway refresh one.
        client.get().uri("/api/v1/profiles/1")
                .cookie(SESSION_COOKIE, session)
                .header(HttpHeaders.AUTHORIZATION, "Bearer forged")
                .exchange().expectStatus().isOk();
        assertThat(SERVICE_REQUESTS).extracting(r -> r.getHeader(HttpHeaders.AUTHORIZATION)).containsOnlyNulls();
        assertThat(AUTH_REQUESTS).noneMatch(seen -> seen.body().contains("grant_type=refresh_token"));

        EntityExchangeResult<Map> csrf = client.get().uri("/csrf").cookie(SESSION_COOKIE, session)
                .exchange().expectStatus().isOk().expectBody(Map.class).returnResult();
        String csrfCookie = cookie(csrf, "__Host-XSRF-TOKEN");
        String csrfToken = String.valueOf(csrf.getResponseBody().get("token"));

        // Writes carry the session's access token. The first one is about to expire, so it is refreshed (once).
        for (int i = 0; i < 2; i++) {
            client.put().uri("/api/v1/profiles/1")
                    .cookie(SESSION_COOKIE, session).cookie("__Host-XSRF-TOKEN", csrfCookie)
                    .header("X-XSRF-TOKEN", csrfToken)
                    .header(HttpHeaders.ORIGIN, ORIGIN)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer forged")
                    .exchange().expectStatus().isOk();
        }
        assertThat(SERVICE_REQUESTS).extracting(r -> r.getHeader(HttpHeaders.AUTHORIZATION))
                .containsExactly(null, "Bearer access-2", "Bearer access-2");
        assertThat(SERVICE_REQUESTS).extracting(r -> r.getHeader("X-Forwarded-Authorization")).containsOnlyNulls();
        // The session id travels in the Cookie header of every one of these calls; no service gets it, yet the token above
        // was still relayed from the session.
        assertThat(SERVICE_REQUESTS).extracting(r -> r.getHeader(HttpHeaders.COOKIE)).containsOnlyNulls();
        assertThat(AUTH_REQUESTS).filteredOn(seen -> seen.body().contains("grant_type=refresh_token"))
                .singleElement().satisfies(seen -> assertThat(seen.body()).contains("refresh_token=refresh-1"));

        client.post().uri("/logout")
                .cookie(SESSION_COOKIE, session).cookie("__Host-XSRF-TOKEN", csrfCookie)
                .header("X-XSRF-TOKEN", csrfToken)
                .header(HttpHeaders.ORIGIN, ORIGIN)
                .exchange().expectStatus().isFound()
                .expectHeader().value(HttpHeaders.LOCATION, location -> assertThat(location)
                        .startsWith(issuer() + "/connect/logout")
                        .contains("id_token_hint=", "post_logout_redirect_uri=" + ORIGIN));

        assertThat(AUTH_REQUESTS).filteredOn(seen -> "/oauth2/revoke".equals(seen.path()))
                .singleElement().satisfies(seen -> {
                    assertThat(seen.body()).contains("token=refresh-2");
                    assertThat(seen.authorization()).isEqualTo("Basic " + Base64.getEncoder()
                            .encodeToString("bored-web:test%2Bsecret%2F%3D".getBytes(StandardCharsets.UTF_8)));
                });
        client.get().uri("/session").cookie(SESSION_COOKIE, session).exchange()
                .expectStatus().isNoContent();
    }

    private static String issuer() {
        return "http://" + AUTH.getHostName() + ":" + AUTH.getPort();
    }

    private static String cookie(EntityExchangeResult<?> result, String name) {
        return result.getResponseHeaders().get(HttpHeaders.SET_COOKIE).stream()
                .filter(header -> header.startsWith(name + "="))
                .map(header -> header.substring(name.length() + 1, header.indexOf(';')))
                .findFirst().orElseThrow();
    }

    private static String claim(String jwt, String name) {
        try {
            return String.valueOf(SignedJWT.parse(jwt).getJWTClaimsSet().getClaim(name));
        } catch (ParseException e) {
            throw new IllegalStateException(e);
        }
    }

    private static String codeResponse() {
        return """
                {"access_token":"access-1","token_type":"Bearer","expires_in":30,"refresh_token":"refresh-1","scope":"openid","id_token":"%s"}
                """.formatted(idToken());
    }

    private static String refreshResponse() {
        return """
                {"access_token":"access-2","token_type":"Bearer","expires_in":900,"refresh_token":"refresh-2"}
                """;
    }

    private static String idToken() {
        try {
            Instant now = Instant.now();
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .issuer(issuer()).audience("bored-web").subject(ACCOUNT_ID).claim("nonce", nonce)
                    .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(300))).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.ES256).keyID(KEY.getKeyID()).build(), claims);
            jwt.sign(new ECDSASigner(KEY));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static ECKey generateKey() {
        try {
            return new ECKeyGenerator(Curve.P_256).keyID("test-key").generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static MockResponse json(String body) {
        return new MockResponse().setBody(body).addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
    }
}
