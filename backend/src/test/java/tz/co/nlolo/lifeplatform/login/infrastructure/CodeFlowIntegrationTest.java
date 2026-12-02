package tz.co.nlolo.lifeplatform.login.infrastructure;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.util.UriComponentsBuilder;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The console's whole sign-in, as the browser and oidc-client-ts drive it (security audit 2026-12-02): the password, the
 * authorize redirect with PKCE, the code exchange, and refreshes -- each refresh token working once (rotation), and no
 * refresh at all once the sign-in is more than 10 hours old (SignInLimit).
 */
@Testcontainers
@AutoConfigureMockMvc
@SpringBootTest(classes = Application.class, properties = {
    "app.login.issuer=http://localhost:5173"})
class CodeFlowIntegrationTest {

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

    private static final String CLIENT = "lifeplatform-spa";
    private static final String REDIRECT = "http://localhost:5173/";
    private static final String PASSWORD = "Flow-Password-1";

    @Autowired private MockMvc mvc;
    @Autowired private LoginAdministration logins;
    @Autowired private JdbcTemplate jdbc;
    private final ObjectMapper json = new ObjectMapper();

    private String agent() {
        String username = "flow." + UUID.randomUUID().toString().substring(0, 8);
        logins.create(new LoginAdministration.NewLogin(username, "Flow Tester", UUID.randomUUID(), List.of("agent"),
            UUID.randomUUID(), null, List.of(), null, PASSWORD, false));
        return username;
    }

    /** Signs in, authorizes with PKCE and exchanges the code: the token response. */
    private JsonNode signInAndGetTokens(String username) throws Exception {
        MockHttpSession session = (MockHttpSession) mvc.perform(post("/login").with(csrf())
                .param("username", username).param("password", PASSWORD))
            .andExpect(status().is3xxRedirection()).andReturn().getRequest().getSession();
        String verifier = UUID.randomUUID() + "-" + UUID.randomUUID();
        String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(
            MessageDigest.getInstance("SHA-256").digest(verifier.getBytes(StandardCharsets.US_ASCII)));

        // In the query string itself, as a browser sends it: the authorization server reads the raw query string, which
        // MockMvc's param() on a GET leaves empty.
        String authorize = UriComponentsBuilder.fromPath("/oauth2/authorize")
            .queryParam("response_type", "code").queryParam("client_id", CLIENT).queryParam("redirect_uri", REDIRECT)
            .queryParam("scope", "openid profile offline_access lifeplatform").queryParam("state", "s")
            .queryParam("code_challenge", challenge).queryParam("code_challenge_method", "S256")
            .encode().build().toUriString();
        MvcResult authorized = mvc.perform(get(java.net.URI.create(authorize)).session(session)).andReturn();
        assertThat(authorized.getResponse().getStatus())
            .as("authorize answered %s: %s", authorized.getResponse().getStatus(),
                authorized.getResponse().getErrorMessage() + " " + authorized.getResponse().getContentAsString())
            .isBetween(300, 399);
        String location = authorized.getResponse().getRedirectedUrl();
        assertThat(location).startsWith(REDIRECT);
        String code = UriComponentsBuilder.fromUriString(location).build().getQueryParams().getFirst("code");
        assertThat(code).isNotBlank();

        String body = mvc.perform(post("/oauth2/token").param("grant_type", "authorization_code").param("code", code)
                .param("redirect_uri", REDIRECT).param("client_id", CLIENT).param("code_verifier", verifier))
            .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return json.readTree(body);
    }

    private MvcResult refresh(String refreshToken) throws Exception {
        return mvc.perform(post("/oauth2/token").param("grant_type", "refresh_token")
            .param("refresh_token", refreshToken).param("client_id", CLIENT)).andReturn();
    }

    @Test
    void theConsoleSignsInAndEachRefreshTokenWorksOnce() throws Exception {
        JsonNode tokens = signInAndGetTokens(agent());
        assertThat(tokens.path("access_token").asText()).isNotBlank();
        assertThat(tokens.path("id_token").asText()).isNotBlank();
        String first = tokens.path("refresh_token").asText();
        assertThat(first).isNotBlank();

        MvcResult renewed = refresh(first);
        assertThat(renewed.getResponse().getStatus()).isEqualTo(200);
        String second = json.readTree(renewed.getResponse().getContentAsString()).path("refresh_token").asText();
        assertThat(second).isNotBlank().isNotEqualTo(first);

        // Rotation: the used one is spent.
        assertThat(refresh(first).getResponse().getStatus()).isEqualTo(400);
        assertThat(refresh(second).getResponse().getStatus()).isEqualTo(200);
    }

    /** Security audit 2026-12-02: the API takes the access token, never the ID token signed beside it. */
    @Test
    void theApiTakesTheAccessTokenAndNeverTheIdToken() throws Exception {
        JsonNode tokens = signInAndGetTokens(agent());

        assertThat(api(tokens.path("access_token").asText())).isNotEqualTo(401);
        assertThat(api(tokens.path("id_token").asText())).isEqualTo(401);
    }

    private int api(String bearer) throws Exception {
        return mvc.perform(get("/me/access").header("X-Workspace", "agent").header("Authorization", "Bearer " + bearer))
            .andReturn().getResponse().getStatus();
    }

    @Test
    void noRefreshOnceTheSignInIsTenHoursOld() throws Exception {
        String username = agent();
        String refreshToken = signInAndGetTokens(username).path("refresh_token").asText();

        // The sign-in eleven hours ago: the auth_time the authorization's ID token carries.
        String metadata = jdbc.queryForObject(
            "SELECT oidc_id_token_metadata FROM public.oauth2_authorization WHERE principal_name = ?",
            String.class, username);
        Matcher authTime = Pattern.compile("\"auth_time\":\\[\"java\\.util\\.Date\",(\\d+)]").matcher(metadata);
        assertThat(authTime.find()).as("auth_time in %s", metadata).isTrue();
        long elevenHoursAgo = System.currentTimeMillis() - java.time.Duration.ofHours(11).toMillis();
        jdbc.update("UPDATE public.oauth2_authorization SET oidc_id_token_metadata = ? WHERE principal_name = ?",
            authTime.replaceFirst("\"auth_time\":[\"java.util.Date\"," + elevenHoursAgo + "]"), username);

        MvcResult refused = refresh(refreshToken);
        assertThat(refused.getResponse().getStatus()).isEqualTo(400);
        assertThat(refused.getResponse().getContentAsString()).contains("invalid_grant");
    }
}
