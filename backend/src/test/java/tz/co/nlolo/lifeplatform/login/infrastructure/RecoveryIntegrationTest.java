package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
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
import tz.co.nlolo.lifeplatform.omnichannel.application.ResetLogins;

import java.net.URI;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;

/**
 * Forgot your password (2026-12-01, ticket 08): /reset reaches agents' and customers' logins only, its link works once
 * for 15 minutes, and a new password set through it texts the person, signs every device out and ends any lock.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(classes = Application.class, properties = {
    "app.login.issuer=http://localhost:5173"})
class RecoveryIntegrationTest {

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
    @Autowired private ResetLogins resetLogins;
    @Autowired private LockingAuthenticationProvider passwordCheck;
    @Autowired private JdbcTemplate jdbc;
    @MockBean private PasswordChangedTexts changedTexts;

    private static final String OLD = "Old-Password-1";

    private String login(List<String> workspaces, UUID party) {
        String username = "07" + String.format("%08d", (long) (Math.random() * 100_000_000L));
        logins.create(new LoginAdministration.NewLogin(username, "Reset Tester", UUID.randomUUID(), workspaces, party,
            null, List.of(), username, OLD, false));
        return username;
    }

    private static String path(String link) {
        return URI.create(link).getPath();
    }

    @Test
    void theOwnAdapterIsWiredAndReachesOnlyAgentsAndCustomers() {
        assertThat(resetLogins.getClass().getSimpleName()).isEqualTo("OwnResetLogins");
        assertThat(resetLogins.find(login(List.of("customer"), UUID.randomUUID()))).isPresent();
        assertThat(resetLogins.find(login(List.of("agent"), UUID.randomUUID()))).isPresent();
        assertThat(resetLogins.find(login(List.of("staff"), null))).isEmpty();
        assertThat(resetLogins.find(login(List.of("customer"), null))).isEmpty();
        assertThat(resetLogins.find("0700000000-nobody")).isEmpty();
        String closed = login(List.of("customer"), UUID.randomUUID());
        logins.setActive(logins.findByUsername(closed).orElseThrow(), false);
        assertThat(resetLogins.find(closed)).isEmpty();
    }

    @Test
    void theLinkLeadsToANewPasswordWhichTextsThePersonAndEndsTheLock() throws Exception {
        String username = login(List.of("customer"), UUID.randomUUID());
        for (int i = 0; i < 10; i++) {
            String guess = "wrong-" + i;
            assertThatThrownBy(() -> passwordCheck.authenticate(
                UsernamePasswordAuthenticationToken.unauthenticated(username, guess))).isInstanceOf(BadCredentialsException.class);
        }
        String link = resetLogins.recoveryLink(resetLogins.find(username).orElseThrow().userId());
        assertThat(link).startsWith("http://localhost:5173/login/reset/");

        MockHttpSession session = (MockHttpSession) mvc.perform(get(path(link)))
            .andExpect(redirectedUrl("/login/reset/new-password")).andReturn().getRequest().getSession();
        mvc.perform(get("/login/reset/new-password").session(session))
            .andExpect(content().string(containsString("Choose a new password")));
        mvc.perform(post("/login/reset/new-password").session(session).with(csrf())
                .param("password", "Brand-New-Pass-3").param("confirm", "Brand-New-Pass-3"))
            .andExpect(content().string(containsString("Password saved")));

        verify(changedTexts).passwordChanged(any(), any(), any());
        // Events are recorded under the stored username (+255..., 2026-12-02), however the number was typed.
        assertThat(jdbc.queryForList("SELECT kind FROM login.sign_in_event WHERE username = ? ORDER BY event_id DESC LIMIT 1",
            String.class, tz.co.nlolo.lifeplatform.login.api.PhoneUsernames.canonical(username)))
            .containsExactly("PASSWORD_RESET");
        // Locked a moment ago; signed in now, with the new password.
        passwordCheck.authenticate(UsernamePasswordAuthenticationToken.unauthenticated(username, "Brand-New-Pass-3"));
    }

    @Test
    void theLinkWorksOnce() throws Exception {
        String username = login(List.of("agent"), UUID.randomUUID());
        String link = resetLogins.recoveryLink(resetLogins.find(username).orElseThrow().userId());

        mvc.perform(get(path(link))).andExpect(redirectedUrl("/login/reset/new-password"));
        mvc.perform(get(path(link))).andExpect(content().string(containsString("This link has expired")));
    }

    @Test
    void theLinkExpiresAfterFifteenMinutes() throws Exception {
        String username = login(List.of("agent"), UUID.randomUUID());
        UUID id = resetLogins.find(username).orElseThrow().userId();
        String link = resetLogins.recoveryLink(id);
        jdbc.update("UPDATE login.recovery_link SET expires_at = now() - interval '1 second' WHERE account_id = ?", id);

        mvc.perform(get(path(link))).andExpect(content().string(containsString("This link has expired")));
    }

    @Test
    void aNewerLinkRetiresTheOlderOne() throws Exception {
        String username = login(List.of("agent"), UUID.randomUUID());
        UUID id = resetLogins.find(username).orElseThrow().userId();
        String older = resetLogins.recoveryLink(id);
        resetLogins.recoveryLink(id);

        mvc.perform(get(path(older))).andExpect(content().string(containsString("This link has expired")));
    }

    @Test
    void theNewPasswordPageIsClosedWithoutALink() throws Exception {
        mvc.perform(get("/login/reset/new-password")).andExpect(content().string(containsString("This link has expired")));
        mvc.perform(get("/login/reset/not-a-real-link")).andExpect(content().string(containsString("This link has expired")));
    }
}
