package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The lockout (2026-12-01, ticket 05; the user's numbers): 10 wrong passwords in 15 minutes lock a username, the lock
 * ends by itself, and every refusal -- wrong username, wrong password, closed, locked -- is the same.
 */
@Testcontainers
@SpringBootTest(classes = Application.class, properties = {
    "app.login.issuer=http://localhost:5173"})
class LockoutIntegrationTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeAll
    static void applyMigration() throws Exception {
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            "db-migrations/login/V1__login.sql", "db-migrations/login/V2__password_history.sql",
            "db-migrations/login/V3__sign_in_events.sql", "db-migrations/login/V4__recovery_links.sql");
    }

    /** A clock the test moves. */
    static final class MovingClock extends Clock {
        Instant now = Instant.parse("2026-12-01T08:00:00Z");
        void forward(Duration d) { now = now.plus(d); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    @Autowired private JdbcClient jdbcClient;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private LoginAccounts accounts;
    @Autowired private PasswordEncoder encoder;
    @Autowired private LoginAdministration logins;
    @Autowired private ApplicationContext context;

    private MovingClock clock;
    private LockingAuthenticationProvider provider;
    private String username;

    @BeforeEach
    void setUp() {
        clock = new MovingClock();
        provider = new LockingAuthenticationProvider(accounts, new SignInEvents(jdbcClient, clock), encoder);
        username = "staff.lock." + UUID.randomUUID().toString().substring(0, 8);
        logins.create(new LoginAdministration.NewLogin(username, "Lock Test", UUID.randomUUID(), List.of("staff"),
            null, null, List.of(), null, "Right-Password-1", false));
    }

    private void attempt(String user, String password) {
        provider.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(user, password));
    }

    private void wrong(String user, int times) {
        for (int i = 0; i < times; i++) {
            String guess = "wrong-" + i;
            assertThatThrownBy(() -> attempt(user, guess)).isInstanceOf(BadCredentialsException.class);
            clock.forward(Duration.ofSeconds(10));
        }
    }

    @Test
    void tenWrongPasswordsLockTheLoginAndTheRightOneIsThenRefusedTheSameWay() {
        wrong(username, 10);

        assertThatThrownBy(() -> attempt(username, "Right-Password-1"))
            .isInstanceOf(BadCredentialsException.class).hasMessage("Bad credentials");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM login.sign_in_event WHERE username = ? AND kind = 'REFUSED_LOCKED'",
            Integer.class, username)).isEqualTo(1);
    }

    @Test
    void nineWrongPasswordsDoNotLock() {
        wrong(username, 9);

        attempt(username, "Right-Password-1");
    }

    @Test
    void theLockEndsByItselfOnceTheFailuresAreOlderThanFifteenMinutes() {
        wrong(username, 10);
        clock.forward(Duration.ofMinutes(10));
        // Hammering a locked login is refused but never counted, so it doesn't stretch the lock.
        assertThatThrownBy(() -> attempt(username, "Right-Password-1")).isInstanceOf(BadCredentialsException.class);
        clock.forward(Duration.ofMinutes(5).plusSeconds(1));

        attempt(username, "Right-Password-1");
    }

    @Test
    void aSuccessfulSignInStartsTheCountAgain() {
        wrong(username, 9);
        attempt(username, "Right-Password-1");
        wrong(username, 9);

        attempt(username, "Right-Password-1");
    }

    @Test
    void aMadeUpUsernameLocksExactlyAsARealOneDoes() {
        String madeUp = "nobody." + UUID.randomUUID().toString().substring(0, 8);
        wrong(madeUp, 10);

        assertThat(new SignInEvents(jdbcClient, clock).isLocked(madeUp)).isTrue();
        assertThatThrownBy(() -> attempt(madeUp, "anything")).isInstanceOf(BadCredentialsException.class)
            .hasMessage("Bad credentials");
    }

    @Test
    void usernamesAreLockedWhateverTheirCase() {
        wrong(username.toUpperCase(), 10);

        assertThatThrownBy(() -> attempt(username, "Right-Password-1")).isInstanceOf(BadCredentialsException.class);
    }

    /** 2026-12-02: a phone login signs in typed the way people write the number, stored +255... */
    @Test
    void aPhoneLoginSignsInWhicheverWayTheNumberIsTyped() {
        String national = "7" + String.valueOf(System.nanoTime()).substring(0, 8).replaceAll("^0", "1");
        logins.create(new LoginAdministration.NewLogin("0" + national, "Phone Test", UUID.randomUUID(), List.of("agent"),
            UUID.randomUUID(), null, List.of(), null, "Right-Password-1", false));

        assertThat(accounts.findByUsername("+255" + national)).isPresent();   // stored one way, whatever form it came in
        attempt("0" + national, "Right-Password-1");
        attempt("0" + national.substring(0, 3) + " " + national.substring(3), "Right-Password-1");
        attempt("255" + national, "Right-Password-1");
        attempt("+255" + national, "Right-Password-1");
    }

    /** 2026-12-02: typing the number in another form never starts a fresh count -- one number, one lockout. */
    @Test
    void aPhoneLoginIsLockedWhicheverWayTheGuessesWereTyped() {
        String national = "6" + String.valueOf(System.nanoTime()).substring(0, 8).replaceAll("^0", "1");
        logins.create(new LoginAdministration.NewLogin("+255" + national, "Phone Lock", UUID.randomUUID(),
            List.of("agent"), UUID.randomUUID(), null, List.of(), null, "Right-Password-1", false));

        wrong("0" + national, 5);
        wrong("+255" + national, 5);

        assertThatThrownBy(() -> attempt("255" + national, "Right-Password-1")).isInstanceOf(BadCredentialsException.class);
    }

    @Test
    void aClosedLoginIsRefusedWithTheSameMessageEvenWithTheRightPassword() {
        UUID id = logins.findByUsername(username).orElseThrow();
        logins.setActive(id, false);

        assertThatThrownBy(() -> attempt(username, "Right-Password-1"))
            .isInstanceOf(BadCredentialsException.class).hasMessage("Bad credentials");
    }

    @Test
    void anUnknownUsernameIsRefusedWithTheSameMessage() {
        assertThatThrownBy(() -> attempt("nobody.at.all", "Right-Password-1"))
            .isInstanceOf(BadCredentialsException.class).hasMessage("Bad credentials");
    }

    @Test
    void everyAttemptIsRecordedWithItsKind() {
        wrong(username, 1);
        attempt(username, "Right-Password-1");

        assertThat(jdbc.queryForList("SELECT kind FROM login.sign_in_event WHERE username = ? ORDER BY event_id",
            String.class, username)).containsExactly("PASSWORD_CHANGED", "FAILED", "SIGNED_IN");
    }

    /** The lock is worth nothing if a second, plain password check exists for Spring to fall back on. */
    @Test
    void theLockingProviderIsTheOnlyWayAPasswordIsChecked() {
        assertThat(context.getBeansOfType(AuthenticationProvider.class)).hasSize(1)
            .allSatisfy((name, bean) -> assertThat(bean).isInstanceOf(LockingAuthenticationProvider.class));
        assertThat(context.getBeansOfType(UserDetailsService.class)).isEmpty();
    }
}
