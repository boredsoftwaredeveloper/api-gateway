package dev.bored.gateway.web;

import dev.bored.gateway.config.WarmupProperties;
import dev.bored.gateway.filter.CloudRunAuthFilter;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import okhttp3.mockwebserver.SocketPolicy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class WarmupControllerTest {

    private static final Duration PATIENT = Duration.ofSeconds(5);

    private final MockWebServer first = new MockWebServer();
    private final MockWebServer second = new MockWebServer();
    private final CloudRunAuthFilter auth = mock(CloudRunAuthFilter.class);

    @BeforeEach
    void startServicesWithoutAnIdToken() throws IOException {
        first.start();
        second.start();
        when(auth.idTokenFor(any())).thenReturn(Mono.empty());
    }

    @AfterEach
    void stopServices() throws IOException {
        first.shutdown();
        second.shutdown();
    }

    private static String base(MockWebServer server) {
        return "http://localhost:" + server.getPort();
    }

    /** Runs the warm-up; fails instead of hanging when it never completes. */
    private void warm(Duration timeout, String... targets) {
        WarmupController controller = new WarmupController(new WarmupProperties(List.of(targets), timeout), auth);
        StepVerifier.create(controller.warmup()).expectComplete().verify(Duration.ofSeconds(10));
    }

    @Test
    void everyTargetGetsAHealthCallWithAnEmptyForwardedAuthorization() throws Exception {
        first.enqueue(new MockResponse().setBody("{\"status\":\"UP\"}"));
        second.enqueue(new MockResponse().setBody("{\"status\":\"UP\"}"));

        warm(PATIENT, base(first), base(second));

        for (MockWebServer server : List.of(first, second)) {
            RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
            assertThat(request).isNotNull();
            assertThat(request.getMethod()).isEqualTo("GET");
            assertThat(request.getPath()).isEqualTo("/actuator/health");
            assertThat(request.getHeader("X-Forwarded-Authorization")).isEmpty();
            assertThat(request.getHeader("Authorization")).isNull();
        }
    }

    @Test
    void aServiceOnCloudRunGetsTheGatewaysIdToken() throws Exception {
        when(auth.idTokenFor(any())).thenReturn(Mono.just("google-id-token"));
        first.enqueue(new MockResponse());

        warm(PATIENT, base(first));

        RecordedRequest request = first.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request).isNotNull();
        assertThat(request.getHeader("Authorization")).isEqualTo("Bearer google-id-token");
        assertThat(request.getHeader("X-Forwarded-Authorization")).isEmpty();
    }

    @Test
    void aTrailingSlashOnTheBaseUrlIsHarmless() throws Exception {
        first.enqueue(new MockResponse());

        warm(PATIENT, base(first) + "/");

        RecordedRequest request = first.takeRequest(1, TimeUnit.SECONDS);
        assertThat(request).isNotNull();
        assertThat(request.getPath()).isEqualTo("/actuator/health");
    }

    @Test
    void aTargetThatIsDownOrFailsDoesNotStopTheOthers() throws Exception {
        first.enqueue(new MockResponse().setResponseCode(503));
        second.enqueue(new MockResponse());

        warm(PATIENT, "http://localhost:0", base(first), base(second));

        assertThat(first.takeRequest(1, TimeUnit.SECONDS)).isNotNull();
        assertThat(second.takeRequest(1, TimeUnit.SECONDS)).isNotNull();
    }

    @Test
    void aTargetThatNeverAnswersIsGivenUpOnAfterTheTimeout() throws Exception {
        first.enqueue(new MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE));
        second.enqueue(new MockResponse());

        warm(Duration.ofSeconds(2), base(first), base(second));

        assertThat(second.takeRequest(1, TimeUnit.SECONDS)).isNotNull();
    }

    @Test
    void answersOnlyAfterTheSlowestTargetHasAnswered() {
        first.enqueue(new MockResponse().setHeadersDelay(500, TimeUnit.MILLISECONDS));
        second.enqueue(new MockResponse());
        long start = System.nanoTime();

        warm(PATIENT, base(first), base(second));

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(450));
    }
}
