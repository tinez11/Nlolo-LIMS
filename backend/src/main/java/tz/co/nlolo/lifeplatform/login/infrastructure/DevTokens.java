package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * DEV ONLY (2026-12-01, ticket 11): an access token for a dev user and their password, for the seed scripts and the
 * e2e suite's API fixtures -- what Authentik's dev-blueprint password grant gave them. Exists only with
 * {@code app.login.dev-tokens=true} (the local profile); production refuses to start with it on
 * (ProductionSettingsGuard).
 *
 * <p>The password goes through the same check as the sign-in page, lock included, and the token carries the same
 * claims, issuer and audience as one from the console's sign-in -- only longer-lived (an hour), since a seed or a spec
 * builds its fixtures with one token.
 */
@RestController
@ConditionalOnProperty(name = "app.login.dev-tokens", havingValue = "true")
class DevTokens {

    static final String PATH = SignInPage.PATH + "/dev-token";
    private static final Duration LIFETIME = Duration.ofHours(1);

    private final LockingAuthenticationProvider passwords;
    private final LoginAccounts accounts;
    private final NimbusJwtEncoder encoder;
    private final String issuer;
    private final String clientId;

    DevTokens(LockingAuthenticationProvider passwords, LoginAccounts accounts, SigningKeys keys,
              @Value("${app.login.issuer}") String issuer, @Value("${app.login.client-id}") String clientId) {
        this.passwords = passwords;
        this.accounts = accounts;
        this.encoder = new NimbusJwtEncoder(keys.signingSource());
        this.issuer = issuer;
        this.clientId = clientId;
    }

    @PostMapping(PATH)
    ResponseEntity<Map<String, Object>> token(@RequestParam String username, @RequestParam String password) {
        try {
            passwords.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(username, password));
        } catch (AuthenticationException e) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(Map.of("error", "invalid_grant"));
        }
        LoginAccounts.LoginAccount account = accounts.findByUsername(username).orElseThrow();
        Instant now = Instant.now();
        JwtClaimsSet.Builder claims = JwtClaimsSet.builder()
            .issuer(issuer).audience(List.of(clientId)).subject(account.accountId().toString())
            .issuedAt(now).notBefore(now).expiresAt(now.plus(LIFETIME)).id(UUID.randomUUID().toString())
            .claim("scope", List.of("openid", "profile", "lifeplatform"));
        AuthorizationServerConfig.platformClaims(account).forEach(claims::claim);
        String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(SignatureAlgorithm.RS256).build(),
            claims.build())).getTokenValue();
        return ResponseEntity.ok(Map.of("access_token", token, "token_type", "Bearer",
            "expires_in", LIFETIME.toSeconds()));
    }
}
