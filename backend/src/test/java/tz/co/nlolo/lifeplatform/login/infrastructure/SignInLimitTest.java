package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.mock.web.MockHttpSession;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A sign-in lasts at most 10 hours from the moment it was completed, on the server itself (security audit 2026-12-02):
 * the sign-in session ends then, and no refresh is granted past it.
 */
class SignInLimitTest {

    private static final Instant NOW = Instant.parse("2026-12-02T12:00:00Z");
    private final SignInLimit filter = new SignInLimit(Clock.fixed(NOW, ZoneOffset.UTC));

    private MockHttpSession pass(Instant signedInAt) throws Exception {
        MockHttpSession session = new MockHttpSession();
        if (signedInAt != null) session.setAttribute(SignInLimit.SIGNED_IN_AT, signedInAt);
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/oauth2/authorize");
        request.setSession(session);
        filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
        return session;
    }

    @Test
    void aSignInOlderThanTenHoursIsEnded() throws Exception {
        assertThat(pass(NOW.minus(Duration.ofHours(10)).minusSeconds(1)).isInvalid()).isTrue();
    }

    @Test
    void aYoungerSignInIsLeftAlone() throws Exception {
        assertThat(pass(NOW.minus(Duration.ofHours(9))).isInvalid()).isFalse();
        assertThat(pass(NOW.minus(Duration.ofHours(10))).isInvalid()).isFalse();
    }

    @Test
    void aSessionNotYetSignedInIsLeftAlone() throws Exception {
        assertThat(pass(null).isInvalid()).isFalse();
    }

    @Test
    void noRefreshPastTenHoursFromTheSignIn() {
        assertThat(SignInLimit.refreshAllowed(NOW.minus(Duration.ofHours(9)), NOW)).isTrue();
        assertThat(SignInLimit.refreshAllowed(NOW.minus(Duration.ofHours(10)).minusSeconds(1), NOW)).isFalse();
        // An authorization with no ID token time (none is issued without one) is judged by its refresh token alone.
        assertThat(SignInLimit.refreshAllowed(null, NOW)).isTrue();
    }
}
