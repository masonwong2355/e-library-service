package com.example.elibrary;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.PlainJWT;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;

/**
 * Real token validation. The other tests use Spring Security's jwt() helper, which stands in for a signed-in user and
 * skips the decoder, so they test authorisation and not authentication. Here the decoder is the real one, configured
 * as in production (issuer, audience, signing keys fetched from a key-set URL), and the tokens are really signed. The
 * key-set URL is a small local server instead of Keycloak. Against the real Keycloak this is checked by hand.
 */
class JwtValidationTest extends IntegrationTest {

    private static final String ISSUER = "http://issuer.test/realms/elibrary";
    private static final String AUDIENCE = "elibrary-api";

    private static final RSAKey SIGNING_KEY = newKey("test-key");
    /** Same key id, different key material: what a forger who guesses the id would have. */
    private static final RSAKey FORGER_KEY = newKey("test-key");
    private static final HttpServer KEY_SET_SERVER = startKeySetServer();

    @DynamicPropertySource
    static void realDecoder(DynamicPropertyRegistry registry) {
        registry.add("spring.security.oauth2.resourceserver.jwt.jwk-set-uri",
                () -> "http://localhost:" + KEY_SET_SERVER.getAddress().getPort() + "/jwks");
        registry.add("spring.security.oauth2.resourceserver.jwt.issuer-uri", () -> ISSUER);
    }

    @Autowired
    MockMvc mvc;

    private static final String LOANS = "/api/v1/loans";
    private static final String CONTENT = "/api/v1/loans/" + UUID.randomUUID() + "/content";

    @Test
    void aValidTokenIsAccepted() throws Exception {
        bearer(LOANS, token(SIGNING_KEY, ISSUER, AUDIENCE, Instant.now().plusSeconds(300))).andExpect(status().isOk());
    }

    @Test
    void aValidTokenGetsPastAuthenticationOnTheContentEndpointToo() throws Exception {
        // 404, not 401: the token was accepted, and there is simply no such loan for this user.
        bearer(CONTENT, token(SIGNING_KEY, ISSUER, AUDIENCE, Instant.now().plusSeconds(300))).andExpect(status().isNotFound());
    }

    @Test
    void anExpiredTokenIsRejected() throws Exception {
        String expired = token(SIGNING_KEY, ISSUER, AUDIENCE, Instant.now().minusSeconds(600));

        bearer(LOANS, expired).andExpect(status().isUnauthorized());
        bearer(CONTENT, expired).andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenForAnotherAudienceIsRejected() throws Exception {
        bearer(LOANS, token(SIGNING_KEY, ISSUER, "some-other-api", Instant.now().plusSeconds(300)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenFromAnotherIssuerIsRejected() throws Exception {
        bearer(LOANS, token(SIGNING_KEY, "http://evil.test/realms/elibrary", AUDIENCE, Instant.now().plusSeconds(300)))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenSignedWithADifferentKeyIsRejected() throws Exception {
        String forged = token(FORGER_KEY, ISSUER, AUDIENCE, Instant.now().plusSeconds(300));

        bearer(LOANS, forged).andExpect(status().isUnauthorized());
        bearer(CONTENT, forged).andExpect(status().isUnauthorized());
    }

    @Test
    void anUnsignedTokenIsRejected() throws Exception {
        var claims = claims(ISSUER, AUDIENCE, Instant.now().plusSeconds(300));

        bearer(LOANS, new PlainJWT(claims).serialize()).andExpect(status().isUnauthorized());
    }

    @Test
    void aTokenWithTamperedClaimsIsRejected() throws Exception {
        String[] parts = token(SIGNING_KEY, ISSUER, AUDIENCE, Instant.now().plusSeconds(300)).split("\\.");
        String otherClaims = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(
                claims(ISSUER, AUDIENCE, Instant.now().plusSeconds(300), "someone-else").toString().getBytes(StandardCharsets.UTF_8));

        bearer(LOANS, parts[0] + "." + otherClaims + "." + parts[2]).andExpect(status().isUnauthorized());
    }

    @Test
    void garbageAndMissingTokensAreRejected() throws Exception {
        bearer(LOANS, "not-a-token").andExpect(status().isUnauthorized());
        mvc.perform(get(LOANS)).andExpect(status().isUnauthorized());
        mvc.perform(get(CONTENT)).andExpect(status().isUnauthorized());
    }

    // ------------------------------------------------------------------ helpers

    private ResultActions bearer(String path, String token) throws Exception {
        return mvc.perform(get(path).header(HttpHeaders.AUTHORIZATION, "Bearer " + token));
    }

    private static JWTClaimsSet claims(String issuer, String audience, Instant expires) {
        return claims(issuer, audience, expires, "user-" + UUID.randomUUID());
    }

    private static JWTClaimsSet claims(String issuer, String audience, Instant expires, String subject) {
        return new JWTClaimsSet.Builder().issuer(issuer).audience(audience).subject(subject)
                .issueTime(new Date()).expirationTime(Date.from(expires)).build();
    }

    private static String token(RSAKey key, String issuer, String audience, Instant expires) {
        try {
            var jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(key.getKeyID()).build(),
                    claims(issuer, audience, expires));
            jwt.sign(new RSASSASigner(key));
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    private static RSAKey newKey(String id) {
        try {
            return new RSAKeyGenerator(2048).keyID(id).generate();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Serves the signing key's public half, the way Keycloak serves its key set. */
    private static HttpServer startKeySetServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("localhost", 0), 0);
            byte[] body = new JWKSet(SIGNING_KEY.toPublicJWK()).toString().getBytes(StandardCharsets.UTF_8);
            server.createContext("/jwks", exchange -> {
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
