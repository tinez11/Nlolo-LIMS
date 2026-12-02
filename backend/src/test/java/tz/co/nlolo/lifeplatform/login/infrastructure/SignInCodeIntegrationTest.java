package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;
import tz.co.nlolo.lifeplatform.login.api.SignInCodeTexts;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrl;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The staff sign-in code (2026-12-01, ticket 06) through the real pages: after the password a staff member is held at
 * the code, not signed in; the right code signs them in; three wrong codes end the sign-in; agents and customers are
 * asked too (2026-12-02), at the phone on their client record; and
 * a temporary password's new-password step comes only after the code. The texting itself is stood in for.
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(classes = Application.class, properties = {
    "app.login.issuer=http://localhost:5173",
    "app.staff-sign-in-code.enabled=true"})
class SignInCodeIntegrationTest {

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
    @MockBean private SignInCodeTexts texts;

    private final AtomicReference<String> lastCode = new AtomicReference<>();

    @BeforeEach
    void captureTexts() {
        when(texts.send(any(), any(), any(), anyString(), any())).thenAnswer(call -> {
            lastCode.set(call.getArgument(3));
            return new SignInCodeTexts.Sent(SignInCodeTexts.Answer.SENT, "99");
        });
    }

    private String login(List<String> workspaces, boolean mustChange) {
        String username = "code." + UUID.randomUUID().toString().substring(0, 8);
        logins.create(new LoginAdministration.NewLogin(username, "Code Tester", UUID.randomUUID(), workspaces, null,
            null, List.of(), "+255700000099", "Right-Password-1", mustChange));
        return username;
    }

    private MockHttpSession password(String username, String expectedRedirect) throws Exception {
        MvcResult result = mvc.perform(post("/login").with(csrf())
                .param("username", username).param("password", "Right-Password-1"))
            .andExpect(status().is3xxRedirection()).andExpect(redirectedUrl(expectedRedirect)).andReturn();
        return (MockHttpSession) result.getRequest().getSession();
    }

    private MvcResult code(MockHttpSession session, String code) throws Exception {
        return mvc.perform(post("/login/code").session(session).with(csrf()).param("code", code)).andReturn();
    }

    private static boolean signedIn(MockHttpSession session) {
        return session.getAttribute("SPRING_SECURITY_CONTEXT") instanceof org.springframework.security.core.context.SecurityContext c
            && c.getAuthentication() != null && c.getAuthentication().isAuthenticated();
    }

    @Test
    void staffAreHeldAtTheCodeAndTheRightCodeSignsThemIn() throws Exception {
        MockHttpSession session = password(login(List.of("staff"), false), "/login/code");
        mvc.perform(get("/login/code").session(session)).andExpect(status().isOk());
        assertThat(signedIn(session)).isFalse();

        MvcResult result = code(session, lastCode.get());

        assertThat(result.getResponse().getRedirectedUrl()).doesNotStartWith("/login");
        assertThat(signedIn((MockHttpSession) result.getRequest().getSession())).isTrue();
    }

    @Test
    void threeWrongCodesEndTheSignIn() throws Exception {
        MockHttpSession session = password(login(List.of("staff"), false), "/login/code");
        mvc.perform(get("/login/code").session(session));
        String wrong = "000000".equals(lastCode.get()) ? "111111" : "000000";

        code(session, wrong);
        code(session, wrong);
        MvcResult third = code(session, wrong);

        assertThat(third.getResponse().getContentAsString()).contains("wrong three times");
        // Even the right code no longer works: the sign-in is over.
        assertThat(code(session, lastCode.get()).getResponse().getRedirectedUrl()).isEqualTo("/login");
        assertThat(signedIn(session)).isFalse();
    }

    /**
     * 2026-12-02 (the user: "do the sms otp for customers and agents"): agents and customers are held at the code too,
     * and the code goes to the phone on their client record (the party the login names).
     */
    @Test
    void agentsAndCustomersAreAskedForACodeSentToTheirClientRecord() throws Exception {
        for (List<String> workspaces : List.of(List.of("agent"), List.of("customer"))) {
            UUID party = UUID.randomUUID();
            String username = "client.code." + UUID.randomUUID().toString().substring(0, 8);
            logins.create(new LoginAdministration.NewLogin(username, "Client Code", UUID.randomUUID(), workspaces, party,
                null, List.of(), null, "Right-Password-1", false));
            MockHttpSession session = password(username, "/login/code");

            mvc.perform(get("/login/code").session(session)).andExpect(status().isOk());
            org.mockito.Mockito.verify(texts).send(any(), any(), org.mockito.ArgumentMatchers.eq(party), anyString(), any());
            mvc.perform(post("/login/code").session(session).with(csrf()).param("code", lastCode.get()))
                .andExpect(status().is3xxRedirection());
            assertThat(signedIn(session)).as("%s signed in after the code", workspaces).isTrue();
        }
    }

    @Test
    void aTemporaryPasswordIsReplacedOnlyAfterTheCode() throws Exception {
        MockHttpSession session = password(login(List.of("staff"), true), "/login/code");
        // Straight to the new-password page: refused, the code comes first.
        mvc.perform(post("/login/new-password").session(session).with(csrf())
                .param("password", "Brand-New-Pass-2").param("confirm", "Brand-New-Pass-2"))
            .andExpect(redirectedUrl("/login"));

        mvc.perform(get("/login/code").session(session));
        assertThat(code(session, lastCode.get()).getResponse().getRedirectedUrl()).isEqualTo("/login/new-password");
        assertThat(signedIn(session)).isFalse();
    }

    @Test
    void noPhoneEndsTheSignInWithItsMessage() throws Exception {
        when(texts.send(any(), any(), any(), anyString(), any()))
            .thenReturn(new SignInCodeTexts.Sent(SignInCodeTexts.Answer.NO_PHONE, null));
        MockHttpSession session = password(login(List.of("staff"), false), "/login/code");

        String page = mvc.perform(get("/login/code").session(session)).andReturn().getResponse().getContentAsString();

        assertThat(page).contains("No phone number is on file for you. Contact the office to add one.");
        assertThat(signedIn(session)).isFalse();
    }
}
