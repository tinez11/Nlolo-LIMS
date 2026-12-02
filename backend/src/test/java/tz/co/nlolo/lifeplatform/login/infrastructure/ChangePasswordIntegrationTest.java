package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;
import tz.co.nlolo.lifeplatform.login.api.PasswordChangedTexts;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Change password (2026-12-01, ticket 07) through the real pages: the current password and the rules are checked, the
 * person is texted, their other devices are signed out, and they go back to the page they came from -- never anywhere
 * off this address.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(classes = Application.class, properties = {
    "app.login.issuer=http://localhost:5173"})
class ChangePasswordIntegrationTest {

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

    @Autowired private MockMvc mvc;
    @Autowired private LoginAdministration logins;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private SigningKeys signingKeys;
    @MockBean private PasswordChangedTexts changedTexts;

    private static final String OLD = "Old-Password-1";
    private static final String NEW = "New-Password-2";

    private String agent() {
        String username = "change." + UUID.randomUUID().toString().substring(0, 8);
        logins.create(new LoginAdministration.NewLogin(username, "Change Tester", UUID.randomUUID(), List.of("agent"),
            UUID.randomUUID(), null, List.of(), null, OLD, false));
        return username;
    }

    private MockHttpSession signIn(String username, String password) throws Exception {
        return (MockHttpSession) mvc.perform(post("/login").with(csrf()).param("username", username)
            .param("password", password)).andExpect(status().is3xxRedirection()).andReturn().getRequest().getSession();
    }

    private org.springframework.test.web.servlet.ResultActions change(MockHttpSession session, String current,
                                                                      String password, String returnTo) throws Exception {
        return mvc.perform(post("/login/change-password").session(session).with(csrf()).param("current", current)
            .param("password", password).param("confirm", password).param("return_to", returnTo));
    }

    /**
     * Found 2026-12-01 (ticket 09): the browser sends the sign-in's session cookie with every API call, and the API's
     * session-fixation protection gave that session a new id on each one -- the sign-in then no longer matched its own
     * ID tokens and sign-out was refused. An API call must leave the sign-in session exactly as it was.
     */
    @Test
    void anApiCallLeavesTheSignInSessionAlone() throws Exception {
        MockHttpSession session = signIn(agent(), OLD);
        String before = session.getId();

        // A REAL bearer token signed with the sign-in's own key, as the console sends: MockMvc's jwt() shortcut skips the
        // bearer filter, and with it the very step that changed the session id -- a test using it passes on the bug.
        java.time.Instant now = java.time.Instant.now();
        String token = new org.springframework.security.oauth2.jwt.NimbusJwtEncoder(signingKeys.signingSource())
            .encode(org.springframework.security.oauth2.jwt.JwtEncoderParameters.from(
                org.springframework.security.oauth2.jwt.JwsHeader.with(
                    org.springframework.security.oauth2.jose.jws.SignatureAlgorithm.RS256).build(),
                org.springframework.security.oauth2.jwt.JwtClaimsSet.builder()
                    .issuer("http://localhost:5173").audience(List.of("lifeplatform-spa"))
                    .subject(UUID.randomUUID().toString()).issuedAt(now).expiresAt(now.plusSeconds(300))
                    .claim("scope", List.of("openid", "lifeplatform"))
                    .claim("roles", List.of("agent")).claim("tenant_id", UUID.randomUUID().toString())
                    .claim("party_id", UUID.randomUUID().toString()).build()))
            .getTokenValue();

        org.springframework.test.web.servlet.MvcResult call = mvc.perform(get("/me/access").session(session)
                .header("X-Workspace", "agent").header("Authorization", "Bearer " + token))
            .andReturn();
        // The token was taken (a refused one never reaches the step that renamed the session, and would pass vacuously).
        assertThat(call.getResponse().getStatus()).isNotEqualTo(401);
        MockHttpSession after = (MockHttpSession) call.getRequest().getSession(false);

        assertThat(after).isNotNull();
        assertThat(after.getId()).isEqualTo(before);
        assertThat(after.isInvalid()).isFalse();
    }

    /**
     * Found by the user, 2026-12-02: a sign-in page left open across a restart sent a form token nobody knew any more,
     * and the person got "Sign-in error ... 403". They go back to the page to try again instead.
     */
    @Test
    void aFormSentAfterItsSessionEndedGoesBackToThePage() throws Exception {
        mvc.perform(post("/login").with(csrf().useInvalidToken()).param("username", "anyone").param("password", "x"))
            .andExpect(redirectedUrl("/login"));
        mvc.perform(post("/login/code").param("code", "123456")).andExpect(redirectedUrl("/login/code"));
    }

    @Test
    void someoneNotSignedInSignsInFirst() throws Exception {
        mvc.perform(get("/login/change-password").param("return_to", "/agents/dashboard"))
            .andExpect(redirectedUrl("/login"));
    }

    @Test
    void theRightCurrentPasswordChangesItTextsThePersonAndGoesBack() throws Exception {
        String username = agent();
        MockHttpSession session = signIn(username, OLD);
        jdbc.update("INSERT INTO public.oauth2_authorization (id, registered_client_id, principal_name,"
            + " authorization_grant_type) VALUES (?, 'console', ?, 'refresh_token')", UUID.randomUUID().toString(), username);

        change(session, OLD, NEW, "/agents/policies").andExpect(redirectedUrl("/agents/policies"));

        verify(changedTexts).passwordChanged(any(), any(), any());
        // Every other device's refresh token is gone.
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.oauth2_authorization WHERE principal_name = ?",
            Integer.class, username)).isZero();
        // The new password signs in; the old one no longer does.
        mvc.perform(post("/login").with(csrf()).param("username", username).param("password", OLD))
            .andExpect(redirectedUrl("/login?error"));
        signIn(username, NEW);
    }

    @Test
    void aWrongCurrentPasswordChangesNothing() throws Exception {
        MockHttpSession session = signIn(agent(), OLD);

        change(session, "not-it", NEW, "/agents/dashboard")
            .andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("Your current password isn’t right.")));
        verify(changedTexts, never()).passwordChanged(any(), any(), any());
    }

    @Test
    void theRulesApply() throws Exception {
        String username = agent();
        MockHttpSession session = signIn(username, OLD);

        change(session, OLD, OLD, "/").andExpect(status().isOk())
            .andExpect(content().string(org.hamcrest.Matchers.containsString("used this password recently")));
        change(session, OLD, "short", "/").andExpect(status().isOk());
        verify(changedTexts, never()).passwordChanged(eq(null), any(), any());
    }

    @Test
    void itNeverSendsAnyoneOffThisAddress() throws Exception {
        MockHttpSession session = signIn(agent(), OLD);

        change(session, OLD, NEW, "//evil.example/steal").andExpect(redirectedUrl("/"));
        assertThat(ChangePasswordPage.safe("https://evil.example")).isEqualTo("/");
        assertThat(ChangePasswordPage.safe("/\\evil.example")).isEqualTo("/");
        assertThat(ChangePasswordPage.safe("/staff/policies")).isEqualTo("/staff/policies");
        // Security audit 2026-12-02: a browser drops a tab or newline from an address and reads "\" as "/", so each of
        // these would have become "//evil.example".
        change(session, NEW, "Third-Password-3", "/\t/evil.example").andExpect(redirectedUrl("/"));
        assertThat(ChangePasswordPage.safe("/\n/evil.example")).isEqualTo("/");
        assertThat(ChangePasswordPage.safe("/x/..\\..\\evil.example")).isEqualTo("/");
        assertThat(ChangePasswordPage.safe("/\u007f/evil.example")).isEqualTo("/");
    }

    /** Security audit 2026-12-02: a try while locked is refused without counting, as on the sign-in page. */
    @Test
    void aTryWhileLockedDoesNotKeepTheLockGoing() throws Exception {
        String username = agent();
        MockHttpSession session = signIn(username, OLD);
        for (int i = 0; i < SignInEvents.LOCK_AFTER; i++) {
            jdbc.update("INSERT INTO login.sign_in_event (username, kind) VALUES (?, 'FAILED')", username);
        }

        change(session, OLD, NEW, "/").andExpect(status().isOk());

        assertThat(jdbc.queryForObject("SELECT count(*) FROM login.sign_in_event WHERE username = ? AND kind = 'FAILED'",
            Integer.class, username)).isEqualTo(SignInEvents.LOCK_AFTER);
        assertThat(jdbc.queryForObject(
            "SELECT count(*) FROM login.sign_in_event WHERE username = ? AND kind = 'REFUSED_LOCKED'",
            Integer.class, username)).isEqualTo(1);
        verify(changedTexts, never()).passwordChanged(any(), any(), any());
    }

    /**
     * Security audit 2026-12-02: bcrypt reads only the first 72 bytes, so a longer password would share its hash with
     * every password starting the same way. 64 characters at most, and 72 bytes.
     */
    @Test
    void aPasswordTooLongForTheHashIsRefused() throws Exception {
        String username = agent();
        MockHttpSession session = signIn(username, OLD);

        change(session, OLD, "a".repeat(65), "/").andExpect(status().isOk());
        // 20 emoji: 40 characters, 80 bytes.
        change(session, OLD, "😀".repeat(20), "/").andExpect(status().isOk());
        verify(changedTexts, never()).passwordChanged(any(), any(), any());

        change(session, OLD, "a".repeat(64), "/").andExpect(redirectedUrl("/"));
    }

    /**
     * Security audit 2026-12-02: a retired signing key checks tokens for an hour more, then never again -- before, a
     * retired key verified for ever, so retiring a leaked key did nothing.
     */
    @Test
    void aRetiredKeyStopsCheckingTokensAfterAnHour() throws Exception {
        java.security.KeyPairGenerator generator = java.security.KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        byte[] recent = generator.generateKeyPair().getPublic().getEncoded();
        byte[] old = generator.generateKeyPair().getPublic().getEncoded();
        String recentId = "retired-recently-" + UUID.randomUUID();
        String oldId = "retired-long-ago-" + UUID.randomUUID();
        jdbc.update("INSERT INTO login.signing_key (key_id, public_key, private_key_enc, retired_at)"
            + " VALUES (?, ?, ?, now() - interval '10 minutes')", recentId, recent, new byte[] {1});
        jdbc.update("INSERT INTO login.signing_key (key_id, public_key, private_key_enc, retired_at)"
            + " VALUES (?, ?, ?, now() - interval '2 hours')", oldId, old, new byte[] {1});

        // A fresh instance: the application's caches what it read for five minutes.
        List<String> ids = new SigningKeys(org.springframework.jdbc.core.simple.JdbcClient.create(jdbc),
                "dev-only-login-key-encryption-key")
            .verificationKeys().stream().map(com.nimbusds.jose.jwk.JWK::getKeyID).toList();

        assertThat(ids).contains(recentId).doesNotContain(oldId);
    }
}
