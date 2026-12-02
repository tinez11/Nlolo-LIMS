package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.login.api.PhoneUsernames;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.util.UUID;

/**
 * The sign-in record and the lockout it drives (2026-12-01, ticket 05; the user's numbers): {@value #LOCK_AFTER} wrong
 * passwords within {@link #WINDOW} since the login's last sign-in or reset lock it, and the lock ends by itself once
 * those failures are older than the window. Attempts refused while locked are recorded but never counted, so hammering a
 * locked login doesn't extend the lock. A successful reset by texted code ends a lock as a sign-in does.
 *
 * <p>Usernames are compared case-insensitively and are NOT required to exist: a made-up username locks exactly as a
 * real one, so the lock tells nobody which usernames are real.
 */
@Component
public class SignInEvents {

    public enum Kind { SIGNED_IN, FAILED, REFUSED_LOCKED, TEMPORARY_PASSWORD, PASSWORD_CHANGED, PASSWORD_RESET, CLOSED, OPENED }

    static final int LOCK_AFTER = 10;
    static final Duration WINDOW = Duration.ofMinutes(15);

    private final JdbcClient jdbc;
    private final Clock clock;

    @Autowired
    public SignInEvents(JdbcClient jdbc) {
        this(jdbc, Clock.systemUTC());
    }

    SignInEvents(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    public void record(String username, UUID accountId, Kind kind, String ip) {
        jdbc.sql("INSERT INTO login.sign_in_event (username, account_id, kind, at, ip) VALUES (:u, :a, :k, :at, :ip)")
            // The stored form: a phone typed as 0625... and +255625... is one username, with one count of failures.
            .param("u", username == null ? "" : PhoneUsernames.canonical(username))
            .param("a", accountId)
            .param("k", kind.name())
            .param("at", Timestamp.from(clock.instant()))
            .param("ip", ip)
            .update();
    }

    /** An event about a known login (a password set, a login closed): recorded under its username. */
    public void recordFor(UUID accountId, Kind kind) {
        jdbc.sql("""
                INSERT INTO login.sign_in_event (username, account_id, kind, at)
                SELECT username, account_id, :k, :at FROM login.account WHERE account_id = :a""")
            .param("k", kind.name())
            .param("at", Timestamp.from(clock.instant()))
            .param("a", accountId)
            .update();
    }

    /** Whether this username is locked now. */
    public boolean isLocked(String username) {
        if (username == null || username.isBlank()) return false;
        Timestamp now = Timestamp.from(clock.instant());
        Integer failures = jdbc.sql("""
                SELECT count(*) FROM login.sign_in_event
                WHERE lower(username) = lower(:u) AND kind = 'FAILED'
                  AND at > :since AND at <= :now
                  AND at > COALESCE((SELECT max(at) FROM login.sign_in_event
                                     WHERE lower(username) = lower(:u) AND kind IN ('SIGNED_IN', 'PASSWORD_RESET')),
                                    '-infinity'::timestamptz)""")
            .param("u", PhoneUsernames.canonical(username))
            .param("since", Timestamp.from(clock.instant().minus(WINDOW)))
            .param("now", now)
            .query(Integer.class).single();
        return failures >= LOCK_AFTER;
    }
}
