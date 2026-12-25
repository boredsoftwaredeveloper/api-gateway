package dev.bored.gateway.security;

import dev.bored.gateway.config.BffProperties;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.client.web.server.ServerOAuth2AuthorizedClientRepository;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.web.server.WebFilterExchange;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

import java.io.IOException;
import java.time.Instant;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RefreshTokenRevokingLogoutHandlerTest {

    private MockWebServer authServer;
    private ServerOAuth2AuthorizedClientRepository authorizedClients;
    private RefreshTokenRevokingLogoutHandler handler;
    private final MockServerWebExchange exchange = MockServerWebExchange.from(MockServerHttpRequest.post("/logout"));
    private final WebFilterExchange webFilterExchange = new WebFilterExchange(exchange, e -> Mono.empty());
    private final Authentication authentication = mock(Authentication.class);

    @BeforeEach
    void setUp() throws IOException {
        authServer = new MockWebServer();
        authServer.start();
        authorizedClients = mock(ServerOAuth2AuthorizedClientRepository.class);
        BffProperties properties = new BffProperties(authServer.url("/").toString().replaceAll("/$", ""), "bored-web", "se+cr/et=",
                "https://app.example", "https://api.example", "__Host-XSRF-TOKEN", new BffProperties.RateLimit(20),
                new BffProperties.GuestRateLimit(120, 600));
        handler = new RefreshTokenRevokingLogoutHandler(authorizedClients, WebClient.create(), properties);
    }

    @AfterEach
    void tearDown() throws IOException {
        authServer.shutdown();
    }

    @Test
    void revokesTheRefreshTokenWithTheClientCredentials() throws InterruptedException {
        authServer.enqueue(new MockResponse());
        whenSessionHasRefreshToken("refresh-9");

        StepVerifier.create(handler.logout(webFilterExchange, authentication)).verifyComplete();

        RecordedRequest request = authServer.takeRequest(2, TimeUnit.SECONDS);
        assertThat(request.getPath()).isEqualTo("/oauth2/revoke");
        assertThat(request.getHeader("Authorization")).isEqualTo("Basic " + java.util.Base64.getEncoder()
                .encodeToString("bored-web:se%2Bcr%2Fet%3D".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        assertThat(request.getBody().readUtf8()).contains("token=refresh-9", "token_type_hint=refresh_token");
    }

    @Test
    void logoutContinuesWhenTheAuthServiceFails() {
        authServer.enqueue(new MockResponse().setResponseCode(500));
        whenSessionHasRefreshToken("refresh-9");

        StepVerifier.create(handler.logout(webFilterExchange, authentication)).verifyComplete();

        assertThat(authServer.getRequestCount()).isEqualTo(1);
    }

    @Test
    void doesNothingWhenThereIsNoRefreshToken() {
        when(authorizedClients.loadAuthorizedClient(any(), any(), any())).thenReturn(Mono.empty());

        StepVerifier.create(handler.logout(webFilterExchange, authentication)).verifyComplete();

        assertThat(authServer.getRequestCount()).isZero();
    }

    private void whenSessionHasRefreshToken(String refreshToken) {
        ClientRegistration registration = ClientRegistration.withRegistrationId(BffProperties.REGISTRATION_ID)
                .clientId("bored-web").authorizationGrantType(org.springframework.security.oauth2.core.AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri("https://api.example/cb").authorizationUri("https://auth.example/a").tokenUri("https://auth.example/t").build();
        OAuth2AccessToken access = new OAuth2AccessToken(OAuth2AccessToken.TokenType.BEARER, "access", Instant.now(), Instant.now().plusSeconds(60));
        OAuth2AuthorizedClient client = new OAuth2AuthorizedClient(registration, "user", access, new OAuth2RefreshToken(refreshToken, Instant.now()));
        when(authorizedClients.loadAuthorizedClient(any(), any(), any())).thenReturn(Mono.just(client));
    }
}
