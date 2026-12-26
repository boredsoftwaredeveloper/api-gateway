package dev.bored.gateway.routes;

import okhttp3.mockwebserver.Dispatcher;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.boot.test.autoconfigure.web.reactive.AutoConfigureWebTestClient;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.reactive.server.EntityExchangeResult;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.csrf;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockOAuth2Client;
import static org.springframework.security.test.web.reactive.server.SecurityMockServerConfigurers.mockOidcLogin;

/**
 * The Hisab Barabar routes as production defines them: the real {@code application.yml} (the test one would replace its
 * routes), the real filter chain and security rules, and a MockWebServer in the place of labs-service. The guest limit
 * is 3 a minute per address here and the labs time limit 2 s, so that the tests can reach them.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        // The test application.yml shadows the main one; this loads the main file on top of it, and its routes win.
        "spring.config.additional-location=file:src/main/resources/application.yml",
        "bored.bff.guest-rate-limit.per-minute=3",
        "resilience4j.timelimiter.instances.labsCircuitBreaker.timeout-duration=2s"})
@AutoConfigureWebTestClient
class LabsRoutesTest {

    private static final String ORIGIN = "http://localhost:4200";
    // The access token that spring-security-test gives a mock client.
    private static final String OWNER_TOKEN = "access-token";
    private static final String BODY = "{\"name\":\"Goa trip\"}";
    private static final String COMPUTE = "/api/v1/expenses/guest/compute";

    private static final MockWebServer LABS = new MockWebServer();
    private static final List<RecordedRequest> LABS_REQUESTS = new CopyOnWriteArrayList<>();
    private static final AtomicInteger NEXT_ADDRESS = new AtomicInteger();

    static {
        LABS.setDispatcher(new Dispatcher() {
            @Override
            public MockResponse dispatch(RecordedRequest request) {
                LABS_REQUESTS.add(request);
                String path = request.getPath();
                if (path.contains("/hangs-up")) {
                    return new MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST);
                }
                MockResponse response = new MockResponse().setBody("{\"from\":\"labs\"}")
                        .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE);
                if (path.contains("/answers-after/")) {
                    response.setHeadersDelay(Long.parseLong(path.substring(path.lastIndexOf('/') + 1)), TimeUnit.MILLISECONDS);
                }
                return response;
            }
        });
        try {
            // Started before the context so the route can point at it.
            LABS.start();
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
        LABS_REQUESTS.clear();
    }

    @AfterAll
    static void stopLabs() throws IOException {
        LABS.shutdown();
    }

    @DynamicPropertySource
    static void wire(DynamicPropertyRegistry registry) {
        // The placeholder of the production application.yml; its routes themselves are not touched.
        registry.add("LABS_SERVICE_URL", () -> LABS.url("/").toString());
    }

    @ParameterizedTest
    @CsvSource({
            "GET,/api/v1/expenses/groups?limit=5&cursor=abc",
            "POST,/api/v1/expenses/groups",
            "PUT,/api/v1/expenses/groups/4d8e1b36",
            "DELETE,/api/v1/expenses/groups/4d8e1b36"})
    void signedInCallsReachLabsWithTheOwnersTokenAndTheSameMethodPathAndQuery(String method, String uri) {
        send(signedIn(), method, uri, null).expectStatus().isOk()
                .expectBody().json("{\"from\":\"labs\"}");

        RecordedRequest seen = onlyLabsRequest();
        assertThat(seen.getMethod()).isEqualTo(method);
        assertThat(seen.getPath()).isEqualTo(uri);
        assertThat(seen.getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + OWNER_TOKEN);
        assertThat(seen.getBody().readUtf8()).isEqualTo(hasBody(method) ? BODY : "");
    }

    @ParameterizedTest
    @CsvSource({
            "GET,/api/v1/expenses/overview",
            "POST,/api/v1/expenses/groups",
            "PUT,/api/v1/expenses/groups/4d8e1b36",
            "DELETE,/api/v1/expenses/groups/4d8e1b36",
            "GET,/api/v1/expenses/guest/split"})
    void anonymousCallsAreRefusedAndLabsSeesNothing(String method, String uri) {
        send(anonymous(), method, uri, null).expectStatus().isUnauthorized();

        assertThat(LABS_REQUESTS).isEmpty();
    }

    @Test
    void patchIsNeverRelayedWhoeverSendsIt() {
        String uri = "/api/v1/expenses/groups/4d8e1b36";

        // From the app's origin the CORS rules, which do not list PATCH, refuse it. Without an Origin header the caller is
        // no browser: anonymous gets 401, and a signed-in one finds no route.
        send(anonymous(), "PATCH", uri, null).expectStatus().isForbidden();
        send(signedIn(), "PATCH", uri, null).expectStatus().isForbidden();
        anonymous().patch().uri(uri).exchange().expectStatus().isUnauthorized();
        signedIn().patch().uri(uri).exchange().expectStatus().is4xxClientError();

        assertThat(LABS_REQUESTS).isEmpty();
    }

    @Test
    void anonymousGuestPostIsForwardedWithNoTokenAndNoSession() {
        EntityExchangeResult<byte[]> result = send(anonymous(), "POST", COMPUTE, nextAddress())
                .expectStatus().isOk().expectBody().returnResult();

        assertThat(new String(result.getResponseBody())).isEqualTo("{\"from\":\"labs\"}");
        RecordedRequest seen = onlyLabsRequest();
        assertThat(seen.getMethod()).isEqualTo("POST");
        assertThat(seen.getPath()).isEqualTo(COMPUTE);
        assertThat(seen.getBody().readUtf8()).isEqualTo(BODY);
        assertThat(seen.getHeader(HttpHeaders.AUTHORIZATION)).isNull();
        assertThat(result.getResponseHeaders().getOrEmpty(HttpHeaders.SET_COOKIE)).noneMatch(cookie -> cookie.startsWith("__Host-SESSION"));
    }

    @Test
    void aGuestPostOfASignedInPersonStillCarriesNoToken() {
        send(signedIn(), "POST", COMPUTE, nextAddress()).expectStatus().isOk();

        assertThat(onlyLabsRequest().getHeader(HttpHeaders.AUTHORIZATION)).isNull();
    }

    @Test
    void theBrowsersCookieNeverReachesLabsButTheOwnersTokenStillDoes() {
        // The Cookie header carries the session id, the browser's only credential. Labs is stateless and takes the owner
        // from the relayed token.
        String cookies = "__Host-SESSION=session-id; __Host-XSRF-TOKEN=csrf-id";
        signedIn().get().uri("/api/v1/expenses/overview").header(HttpHeaders.COOKIE, cookies).exchange().expectStatus().isOk();
        anonymous().post().uri(COMPUTE).header(HttpHeaders.COOKIE, cookies).header(HttpHeaders.ORIGIN, ORIGIN)
                .header("X-Forwarded-For", nextAddress()).contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().isOk();

        assertThat(LABS_REQUESTS).hasSize(2).allSatisfy(seen -> assertThat(seen.getHeader(HttpHeaders.COOKIE)).isNull());
        assertThat(LABS_REQUESTS.get(0).getHeader(HttpHeaders.AUTHORIZATION)).isEqualTo("Bearer " + OWNER_TOKEN);
    }

    @Test
    void guestPostsNeedTheCsrfTokenAndTheAppOrigin() {
        send(client, "POST", COMPUTE, nextAddress()).expectStatus().isForbidden();
        client.mutateWith(csrf()).post().uri(COMPUTE)
                .header(HttpHeaders.ORIGIN, "https://evil.example").header("X-Forwarded-For", nextAddress())
                .contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().isForbidden();

        assertThat(LABS_REQUESTS).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "/api/v1/expenses/guest/../overview",
            "/api/v1/expenses//guest/split",
            "/api/v1/expenses/Guest/split",
            "/api/v1/expenses/guest%2Fsplit"})
    void pathTricksDoNotReachLabsAnonymously(String path) {
        // Spring Security's firewall answers 400 to all but the uppercase path, which is just not the guest path (401).
        client.mutateWith(csrf()).post().uri(URI.create("http://localhost:8080" + path))
                .header(HttpHeaders.ORIGIN, ORIGIN).header("X-Forwarded-For", nextAddress())
                .contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().is4xxClientError();

        assertThat(LABS_REQUESTS).isEmpty();
    }

    @Test
    void guestCallsOverTheLimitGetTheErrorOfTheContractAndNeverReachLabs() {
        String address = nextAddress();
        for (int i = 0; i < 3; i++) {
            send(anonymous(), "POST", COMPUTE, address).expectStatus().isOk();
        }

        send(anonymous(), "POST", COMPUTE, address).expectStatus().isEqualTo(429)
                .expectHeader().value(HttpHeaders.RETRY_AFTER, seconds -> assertThat(Long.parseLong(seconds)).isBetween(1L, 60L))
                .expectHeader().valueEquals(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, ORIGIN)
                .expectBody()
                .jsonPath("$.status").isEqualTo(429)
                .jsonPath("$.error").isEqualTo("Too Many Requests")
                .jsonPath("$.message").isEqualTo("Too many requests. Try again shortly.")
                .jsonPath("$.path").isEqualTo(COMPUTE)
                .jsonPath("$.timestamp").isNotEmpty();

        assertThat(LABS_REQUESTS).hasSize(3);
        send(anonymous(), "POST", COMPUTE, nextAddress()).expectStatus().isOk();
    }

    @Test
    void whenLabsHangsUpTheFallbackAnswersWritesAndGuestPostsToo() {
        expectLabsFallback(send(signedIn(), "PUT", "/api/v1/expenses/hangs-up", null));
        expectLabsFallback(send(anonymous(), "POST", "/api/v1/expenses/guest/hangs-up", nextAddress()));
    }

    @Test
    void labsHasItsOwnTimeLimit() {
        expectLabsFallback(send(signedIn(), "GET", "/api/v1/expenses/answers-after/3000", null));
        send(signedIn(), "GET", "/api/v1/expenses/answers-after/1000", null).expectStatus().isOk();
    }

    @Test
    void productionGivesLabsFiftySecondsWhileEveryoneElseKeepsTheDefault() throws IOException {
        PropertySource<?> production = new YamlPropertySourceLoader()
                .load("production", new FileSystemResource("src/main/resources/application.yml")).get(0);

        assertThat(DurationStyle.detectAndParse((String) production.getProperty("resilience4j.timelimiter.instances.labsCircuitBreaker.timeout-duration")))
                .isEqualTo(Duration.ofSeconds(50));
        assertThat(DurationStyle.detectAndParse((String) production.getProperty("resilience4j.timelimiter.configs.default.timeout-duration")))
                .isEqualTo(Duration.ofSeconds(30));
        assertThat(production.containsProperty("resilience4j.timelimiter.instances.profileCircuitBreaker.timeout-duration")).isFalse();
    }

    private WebTestClient signedIn() {
        // TokenRelay=bored asks for the authorized client of the registration "bored".
        return client.mutateWith(mockOidcLogin()).mutateWith(mockOAuth2Client("bored")).mutateWith(csrf());
    }

    private WebTestClient anonymous() {
        return client.mutateWith(csrf());
    }

    /** A call as the browser makes it: from the app's origin, with a body where the method has one. */
    private static WebTestClient.ResponseSpec send(WebTestClient caller, String method, String uri, String address) {
        WebTestClient.RequestBodySpec request = caller.method(HttpMethod.valueOf(method)).uri(uri).header(HttpHeaders.ORIGIN, ORIGIN);
        if (address != null) {
            request.header("X-Forwarded-For", address);
        }
        if (hasBody(method)) {
            return request.contentType(MediaType.APPLICATION_JSON).bodyValue(BODY).exchange();
        }
        return request.exchange();
    }

    private static boolean hasBody(String method) {
        return "POST".equals(method) || "PUT".equals(method);
    }

    private static void expectLabsFallback(WebTestClient.ResponseSpec response) {
        response.expectStatus().isEqualTo(503)
                .expectBody()
                .jsonPath("$.status").isEqualTo(503)
                .jsonPath("$.error").isEqualTo("SERVICE_UNAVAILABLE")
                .jsonPath("$.message").isEqualTo("Labs Service is currently unavailable. Please try again later.")
                .jsonPath("$.path").isEqualTo("/fallback/labs");
    }

    private static RecordedRequest onlyLabsRequest() {
        assertThat(LABS_REQUESTS).hasSize(1);
        return LABS_REQUESTS.get(0);
    }

    /** Every test calls from addresses of its own, so the per-address limit of three never counts against another. */
    private static String nextAddress() {
        return "198.51.100." + NEXT_ADDRESS.incrementAndGet();
    }
}
