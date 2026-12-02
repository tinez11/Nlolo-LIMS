package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tz.co.nlolo.lifeplatform.login.api.PasswordChangedTexts;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Setting a login's password, and the rules a person's own new password must meet (2026-12-01): 8 to 64 characters,
 * not the username, and not any of the last 3 passwords the login was given -- which includes a temporary password an
 * administrator issued, so the person can't keep the one the administrator knows. The rules are carried over from
 * Keycloak; the history rule returns with our own sign-in (Authentik kept it for its paid edition).
 */
@Component
public class Passwords {

    /** One rule a new password broke; the page shows its words. */
    public enum Broken { WRONG_LENGTH, IS_USERNAME, USED_RECENTLY }

    static final int MIN_LENGTH = 8;
    /**
     * The longest password (security audit 2026-12-02): bcrypt reads only the first 72 BYTES, so two long passwords
     * sharing those would both work (and the Spring Security of Boot 3.3 says nothing, CVE-2025-22228). 64 characters,
     * and never more than {@link #MAX_BYTES} in UTF-8 -- a phone keyboard's accented or emoji characters take several.
     */
    static final int MAX_LENGTH = 64;
    static final int MAX_BYTES = 72;
    static final int HISTORY = 3;

    private final JdbcClient jdbc;
    private final PasswordEncoder encoder;
    private final SignInEvents events;
    private final PasswordChangedTexts changedTexts;

    public Passwords(JdbcClient jdbc, PasswordEncoder encoder, SignInEvents events, PasswordChangedTexts changedTexts) {
        this.jdbc = jdbc;
        this.encoder = encoder;
        this.events = events;
        this.changedTexts = changedTexts;
    }

    /**
     * The person set their OWN password (Change password, after a temporary one, or a reset): set it, and text them
     * that it changed -- the text they didn't expect is how they learn someone else has their account. Never for an
     * administrator's temporary password or the first administrator's setup, which use {@link #set}.
     */
    public void setOwn(LoginAccounts.LoginAccount account, String password) {
        set(account.accountId(), password, false);
        changedTexts.passwordChanged(account.tenantId(), account.accountId(), account.partyId());
    }

    /** The rules {@code candidate} breaks for this login; empty when it may be used. */
    public List<Broken> check(UUID accountId, String username, String candidate) {
        List<Broken> broken = new ArrayList<>();
        if (candidate == null || candidate.length() < MIN_LENGTH || candidate.length() > MAX_LENGTH
                || candidate.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > MAX_BYTES) {
            broken.add(Broken.WRONG_LENGTH);
        }
        if (candidate != null && username != null && candidate.strip().equalsIgnoreCase(username.strip())) {
            broken.add(Broken.IS_USERNAME);
        }
        if (candidate != null && recentHashes(accountId).stream().anyMatch(h -> encoder.matches(candidate, h))) {
            broken.add(Broken.USED_RECENTLY);
        }
        return broken;
    }

    /** Sets the password and records it in the history; {@code mustChange} makes it a one-time password. */
    @Transactional
    public void set(UUID accountId, String password, boolean mustChange) {
        String hash = encoder.encode(password);
        int updated = jdbc.sql("""
                UPDATE login.account SET password_hash = :hash, must_change_password = :mustChange, updated_at = now()
                WHERE account_id = :id""")
            .param("hash", hash).param("mustChange", mustChange).param("id", accountId).update();
        if (updated == 0) throw new tz.co.nlolo.lifeplatform.login.api.LoginAdministration.NoSuchLogin(accountId);
        jdbc.sql("INSERT INTO login.password_history (account_id, password_hash) VALUES (:id, :hash)")
            .param("id", accountId).param("hash", hash).update();
        // Only the last few are ever compared; older ones are of no use and are not kept.
        jdbc.sql("""
                DELETE FROM login.password_history WHERE account_id = :id AND ctid NOT IN (
                    SELECT ctid FROM login.password_history WHERE account_id = :id ORDER BY set_at DESC LIMIT :keep)""")
            .param("id", accountId).param("keep", HISTORY).update();
        events.recordFor(accountId, mustChange ? SignInEvents.Kind.TEMPORARY_PASSWORD : SignInEvents.Kind.PASSWORD_CHANGED);
    }

    /** Whether {@code password} is this login's current one. */
    public boolean matchesCurrent(String password, String currentHash) {
        return currentHash != null && password != null && encoder.matches(password, currentHash);
    }

    private List<String> recentHashes(UUID accountId) {
        if (accountId == null) return List.of();
        return jdbc.sql("""
                SELECT password_hash FROM login.password_history WHERE account_id = :id
                ORDER BY set_at DESC LIMIT :keep""")
            .param("id", accountId).param("keep", HISTORY).query(String.class).list();
    }
}
