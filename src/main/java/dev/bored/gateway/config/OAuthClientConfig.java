package dev.bored.gateway.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.oauth2.client.oidc.authentication.ReactiveOidcIdTokenDecoderFactory;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoderFactory;
import org.springframework.security.oauth2.client.registration.InMemoryReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.client.registration.ReactiveClientRegistrationRepository;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;

import java.util.Map;

/**
 * Registers the auth service as the single OAuth2/OIDC provider. Built in code (not through
 * {@code spring.security.oauth2.client.*}) for two reasons: the endpoints come straight from the configured issuer
 * so startup never depends on a discovery call, and the OIDC {@code end_session_endpoint} that logout needs can be
 * set, which the properties binding cannot do.
 *
 * @author Bored Software Developer
 * @since 2026-12-26
 */
@Configuration
@EnableConfigurationProperties(BffProperties.class)
public class OAuthClientConfig {

    @Bean
    public ReactiveClientRegistrationRepository clientRegistrationRepository(BffProperties properties) {
        String issuer = properties.issuer();
        ClientRegistration registration = ClientRegistration.withRegistrationId(BffProperties.REGISTRATION_ID)
                .clientId(properties.clientId())
                .clientSecret(properties.clientSecret())
                .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
                .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
                .redirectUri(properties.redirectUri())
                .scope("openid")
                .authorizationUri(issuer + "/oauth2/authorize")
                .tokenUri(issuer + "/oauth2/token")
                .jwkSetUri(issuer + "/oauth2/jwks")
                .issuerUri(issuer)
                .userNameAttributeName("sub")
                .providerConfigurationMetadata(Map.of(
                        "end_session_endpoint", issuer + "/connect/logout",
                        "revocation_endpoint", issuer + "/oauth2/revoke"))
                .clientName("bored")
                .build();
        return new InMemoryReactiveClientRegistrationRepository(registration);
    }

    /** The auth service signs with ES256; Spring's default expectation for ID tokens is RS256. */
    @Bean
    public ReactiveJwtDecoderFactory<ClientRegistration> idTokenDecoderFactory() {
        ReactiveOidcIdTokenDecoderFactory factory = new ReactiveOidcIdTokenDecoderFactory();
        factory.setJwsAlgorithmResolver(registration -> SignatureAlgorithm.ES256);
        return factory;
    }
}
