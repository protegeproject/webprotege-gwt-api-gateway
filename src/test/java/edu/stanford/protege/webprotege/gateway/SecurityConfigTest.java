package edu.stanford.protege.webprotege.gateway;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.autoconfigure.amqp.RabbitAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Instant;
import java.util.Date;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The issuer is a host that cannot be resolved, so these tests also show that the gateway starts, and checks the
 * issuer of a token, without contacting the public Keycloak URL.
 */
@SpringBootTest(classes = SecurityConfigTest.TestApp.class)
@AutoConfigureMockMvc
class SecurityConfigTest {

    private static final String ISSUER = "https://keycloak.invalid/realms/webprotege";

    private static final RSAKey KEY = generateKey();

    private static HttpServer jwksServer;

    @Autowired
    private MockMvc mockMvc;

    @DynamicPropertySource
    static void tokenProperties(DynamicPropertyRegistry registry) throws Exception {
        var body = new JWKSet(KEY.toPublicJWK()).toString().getBytes();
        jwksServer = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        jwksServer.createContext("/certs", exchange -> {
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        jwksServer.start();
        var jwksUri = "http://localhost:" + jwksServer.getAddress().getPort() + "/certs";
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri", () -> jwksUri);
    }

    @AfterAll
    static void stopJwksServer() {
        jwksServer.stop(0);
    }

    @Test
    void shouldRejectRequestWithoutToken() throws Exception {
        mockMvc.perform(get("/test")).andExpect(status().isUnauthorized());
    }

    @Test
    void shouldAcceptTokenFromConfiguredIssuer() throws Exception {
        mockMvc.perform(get("/test").header("Authorization", "Bearer " + token(ISSUER)))
               .andExpect(status().isOk());
    }

    @Test
    void shouldRejectTokenFromOtherIssuer() throws Exception {
        mockMvc.perform(get("/test").header("Authorization", "Bearer " + token("https://other.invalid/realms/webprotege")))
               .andExpect(status().isUnauthorized());
    }

    @Test
    void shouldNotOfferBrowserLoginByDefault() throws Exception {
        mockMvc.perform(get("/test").accept(MediaType.TEXT_HTML)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/oauth2/authorization/keycloak")).andExpect(status().isUnauthorized());
    }

    /**
     * Explicit endpoints instead of an issuer-uri, so that Keycloak is not contacted at startup.
     */
    @Nested
    @TestPropertySource(properties = {
            "spring.security.oauth2.client.registration.keycloak.client-id=webprotege",
            "spring.security.oauth2.client.registration.keycloak.authorization-grant-type=authorization_code",
            "spring.security.oauth2.client.registration.keycloak.redirect-uri={baseUrl}/login/oauth2/code/{registrationId}",
            "spring.security.oauth2.client.registration.keycloak.scope=openid",
            "spring.security.oauth2.client.provider.keycloak.authorization-uri=" + ISSUER + "/protocol/openid-connect/auth",
            "spring.security.oauth2.client.provider.keycloak.token-uri=" + ISSUER + "/protocol/openid-connect/token",
            "spring.security.oauth2.client.provider.keycloak.jwk-set-uri=" + ISSUER + "/protocol/openid-connect/certs",
            "spring.security.oauth2.client.provider.keycloak.user-info-uri=" + ISSUER + "/protocol/openid-connect/userinfo"
    })
    class WithLoginClient {

        // The outer class's MockMvc belongs to the application without a login client.
        @Autowired
        private MockMvc loginMockMvc;

        @Test
        void shouldSendBrowserToKeycloak() throws Exception {
            loginMockMvc.perform(get("/oauth2/authorization/keycloak"))
                   .andExpect(status().is3xxRedirection())
                   .andExpect(header().string("Location", startsWith(ISSUER + "/protocol/openid-connect/auth?")));
        }

        @Test
        void shouldStillCheckTokens() throws Exception {
            loginMockMvc.perform(get("/test").header("Authorization", "Bearer " + token(ISSUER)))
                   .andExpect(status().isOk());
            loginMockMvc.perform(get("/test").header("Authorization", "Bearer " + token("https://other.invalid/realms/webprotege")))
                   .andExpect(status().isUnauthorized());
        }
    }

    private static RSAKey generateKey() {
        try {
            return new RSAKeyGenerator(2048).keyID("test").generate();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String token(String issuer) throws Exception {
        var claims = new JWTClaimsSet.Builder()
                .issuer(issuer)
                .subject("test-user")
                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .build();
        var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
        jwt.sign(new RSASSASigner(KEY));
        return jwt.serialize();
    }

    @EnableAutoConfiguration(exclude = RabbitAutoConfiguration.class)
    @Import({SecurityConfig.class, KeycloakLogoutHandler.class, TestController.class})
    static class TestApp {
    }

    @RestController
    static class TestController {
        @GetMapping("/test")
        String test() {
            return "ok";
        }
    }
}
