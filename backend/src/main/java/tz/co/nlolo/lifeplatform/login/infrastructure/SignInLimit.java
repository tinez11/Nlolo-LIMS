package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * A sign-in lasts at most {@link #LASTS} from the moment it was completed (security audit 2026-12-02). Authentik ended
 * its session 10 hours after sign-in whatever happened in between; until this, ours only timed out after 10 IDLE hours,
 * and a refresh-token chain renewed every 30 minutes had no end at all -- only the console's own sessionCap.ts stopped
 * it, which someone holding a stolen refresh token does not run.
 *
 * <p>Two places hold the limit:
 * <ul>
 *   <li>this filter, in front of the sign-in and authorization chains: a sign-in session older than the limit is ended,
 *   so the next page load asks for the password again;</li>
 *   <li>{@link #refreshAllowed}, asked by the token claims on every refresh: the refresh is refused once the sign-in the
 *   authorization came from ({@code auth_time} in its ID token) is older than the limit.</li>
 * </ul>
 */
class SignInLimit extends OncePerRequestFilter {

    static final Duration LASTS = Duration.ofHours(10);
    /** When the sign-in was completed, in the sign-in session (SignInSteps sets it). */
    static final String SIGNED_IN_AT = SignInLimit.class.getName() + ".SIGNED_IN_AT";

    private final Clock clock;

    /**
     * System time, like the rest of the sign-in (SignInSteps, SignInCodePage) -- never the platform's Clock bean, which
     * tests fix to other dates and which would end every session at once.
     */
    SignInLimit() {
        this(Clock.systemUTC());
    }

    SignInLimit(Clock clock) {
        this.clock = clock;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        HttpSession session = request.getSession(false);
        if (session != null && session.getAttribute(SIGNED_IN_AT) instanceof Instant at && !withinLimit(at, clock.instant())) {
            session.invalidate();
        }
        chain.doFilter(request, response);
    }

    /** Marks this session's sign-in as completed now. */
    static void signedIn(HttpSession session) {
        session.setAttribute(SIGNED_IN_AT, Instant.now());
    }

    /** Whether a refresh may still be granted for a sign-in at {@code authTime}; true when it is not known. */
    static boolean refreshAllowed(Instant authTime, Instant now) {
        return authTime == null || withinLimit(authTime, now);
    }

    private static boolean withinLimit(Instant at, Instant now) {
        return !at.plus(LASTS).isBefore(now);
    }
}
