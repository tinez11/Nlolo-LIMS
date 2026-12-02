package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * The links /reset hands out after a right code (2026-12-01, ticket 08): {@code <issuer>/login/reset/<secret>}, 32
 * random bytes, working ONCE for {@link #VALID_FOR}. Only the secret's SHA-256 is stored. A newer link for the same
 * login retires any older one still open.
 */
@Component
class RecoveryLinks {

    static final Duration VALID_FOR = Duration.ofMinutes(15);

    private final JdbcClient jdbc;
    private final String issuer;
    private final SecureRandom random = new SecureRandom();

    RecoveryLinks(JdbcClient jdbc, @Value("${app.login.issuer}") String issuer) {
        this.jdbc = jdbc;
        this.issuer = issuer.endsWith("/") ? issuer.substring(0, issuer.length() - 1) : issuer;
    }

    @Transactional
    String issue(UUID accountId) {
        byte[] secret = new byte[32];
        random.nextBytes(secret);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        Instant now = Instant.now();
        jdbc.sql("UPDATE login.recovery_link SET used_at = :now WHERE account_id = :a AND used_at IS NULL")
            .param("now", Timestamp.from(now)).param("a", accountId).update();
        jdbc.sql("""
                INSERT INTO login.recovery_link (token_hash, account_id, created_at, expires_at)
                VALUES (:h, :a, :now, :expires)""")
            .param("h", hash(token)).param("a", accountId).param("now", Timestamp.from(now))
            .param("expires", Timestamp.from(now.plus(VALID_FOR))).update();
        return issuer + RecoveryPage.PATH + "/" + token;
    }

    /** Uses the link: its login when it is open and unexpired -- and then never again -- else empty. */
    @Transactional
    Optional<UUID> use(String token) {
        if (token == null || token.length() > 100) return Optional.empty();
        return jdbc.sql("""
                UPDATE login.recovery_link SET used_at = now()
                WHERE token_hash = :h AND used_at IS NULL AND expires_at > now()
                RETURNING account_id""")
            .param("h", hash(token)).query(UUID.class).optional();
    }

    private static String hash(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
