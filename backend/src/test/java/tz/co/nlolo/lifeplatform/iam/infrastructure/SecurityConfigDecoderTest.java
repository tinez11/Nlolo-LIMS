package tz.co.nlolo.lifeplatform.iam.infrastructure;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;

import java.time.Instant;
import java.util.Date;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The decoder SecurityConfig really builds: tokens checked with our own sign-in's keys, in process (2026-12-01; the
 * network decoder for an outside issuer went with Authentik). The signature alone is not enough -- the token must also
 * name this issuer and be meant for the console (the rules carried over from 2026-11-19).
 */
class SecurityConfigDecoderTest {

    private static final String ISSUER = "http://localhost:5173";
    private static final String AUDIENCE = "lifeplatform-spa";

    private static RSAKey key;
    private static JwtDecoder decoder;

    @BeforeAll
    static void keys() throws Exception {
        key = new RSAKeyGenerator(2048).keyID("test-key").generate();
        JWKSource<SecurityContext> keys = (selector, context) -> selector.select(new JWKSet(key.toPublicJWK()));
        decoder = SecurityConfig.ownDecoder(keys, ISSUER, AUDIENCE);
    }

    private static String signedToken(RSAKey signer, String tokenIssuer, String... audience) throws Exception {
        return signed(signer, tokenIssuer, true, audience);
    }

    /** An access token carries scope; an ID token (scope false) never does. */
    private static String signed(RSAKey signer, String tokenIssuer, boolean accessToken, String... audience)
            throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
            .issuer(tokenIssuer)
            .subject("00000000-0000-0000-0000-000000000001")
            .issueTime(Date.from(Instant.now()))
            .expirationTime(Date.from(Instant.now().plusSeconds(300)));
        if (accessToken) claims.claim("scope", List.of("openid", "lifeplatform"));
        else claims.claim("auth_time", Date.from(Instant.now())).claim("sid", "a-session");
        if (audience.length > 0) claims.audience(List.of(audience));
        SignedJWT jwt = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signer.getKeyID()).build(),
            claims.build());
        jwt.sign(new RSASSASigner(signer));
        return jwt.serialize();
    }

    @Test
    void ourOwnTokenForThisClientIsAccepted() throws Exception {
        assertThat(decoder.decode(signedToken(key, ISSUER, AUDIENCE)).getSubject())
            .isEqualTo("00000000-0000-0000-0000-000000000001");
    }

    @Test
    void anotherIssuerIsRefusedEvenWhenTheSignatureIsGood() {
        assertThatThrownBy(() -> decoder.decode(signedToken(key, "https://other.example", AUDIENCE)))
            .isInstanceOf(JwtValidationException.class)
            .hasMessageContaining("iss");
    }

    @Test
    void anotherClientIsRefused() {
        assertThatThrownBy(() -> decoder.decode(signedToken(key, ISSUER, "some-other-application")))
            .isInstanceOf(JwtValidationException.class)
            .hasMessageContaining("aud");
    }

    @Test
    void aTokenNamingNoAudienceIsRefused() {
        assertThatThrownBy(() -> decoder.decode(signedToken(key, ISSUER)))
            .isInstanceOf(JwtValidationException.class)
            .hasMessageContaining("aud");
    }

    /**
     * Security audit 2026-12-02: an ID token is signed with the same key, for the same audience, but it is not an API
     * token -- it lives 30 minutes and travels in the sign-out address.
     */
    @Test
    void anIdTokenIsNotAnApiToken() {
        assertThatThrownBy(() -> decoder.decode(signed(key, ISSUER, false, AUDIENCE)))
            .isInstanceOf(JwtValidationException.class)
            .hasMessageContaining("scope");
    }

    @Test
    void aTokenSignedWithAnyOtherKeyIsRefused() throws Exception {
        RSAKey stranger = new RSAKeyGenerator(2048).keyID("test-key").generate();

        assertThatThrownBy(() -> decoder.decode(signedToken(stranger, ISSUER, AUDIENCE)))
            .isInstanceOf(BadJwtException.class);
    }
}
