package tz.co.nlolo.lifeplatform.login;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.Application;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;
import tz.co.nlolo.lifeplatform.distribution.api.InvalidAgentStateException;
import tz.co.nlolo.lifeplatform.distribution.application.AgentLogins;
import tz.co.nlolo.lifeplatform.iam.application.StaffLogins;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;
import tz.co.nlolo.lifeplatform.omnichannel.api.PortalAccessRefusedException;
import tz.co.nlolo.lifeplatform.omnichannel.application.CustomerAccounts;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * One login per person in our own sign-in (2026-12-01, ticket 04): the agent page and the portal invite share a
 * person's login, never anyone else's, and taking a workspace away signs the person out and closes the login only
 * when nothing is left. Runs with our own sign-in switched on, so the platform's real adapters are the ones wired.
 */
@Testcontainers
@SpringBootTest(classes = Application.class, properties = {
    "app.login.issuer=http://localhost:5173"})
class LoginAdministrationIntegrationTest {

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

    @Autowired private LoginAdministration logins;
    @Autowired private AgentLogins agentLogins;
    @Autowired private CustomerAccounts customerAccounts;
    @Autowired private StaffLogins staffLogins;
    @Autowired private JdbcTemplate jdbc;

    private static final UUID TENANT = UUID.fromString("11111111-1111-1111-1111-111111111111");

    private static String phone() {
        return "07" + String.format("%08d", (long) (Math.random() * 100_000_000L));
    }

    private Map<String, Object> row(String id) {
        return jdbc.queryForMap("SELECT active, must_change_password, password_hash, workspaces, party_id"
            + " FROM login.account WHERE account_id = ?::uuid", id);
    }

    private List<String> workspaces(String id) throws Exception {
        return Arrays.asList((String[]) ((java.sql.Array) row(id).get("workspaces")).getArray());
    }

    @Test
    void theSwitchWiresOurOwnAdapters() {
        assertThat(agentLogins.getClass().getSimpleName()).isEqualTo("OwnAgentLogins");
        assertThat(customerAccounts.getClass().getSimpleName()).isEqualTo("OwnCustomerAccounts");
        assertThat(staffLogins.getClass().getSimpleName()).isEqualTo("OwnStaffLogins");
    }

    @Test
    void anAgentGetsALoginWithNoPasswordYet() throws Exception {
        String id = agentLogins.create(phone(), null, "Amina Agent", TENANT, UUID.randomUUID());

        assertThat(workspaces(id)).containsExactly("agent");
        assertThat(row(id)).containsEntry("active", true).containsEntry("must_change_password", true)
            .containsEntry("password_hash", null);
    }

    @Test
    void thePortalInviteOfTheSamePersonJoinsTheirAgentLogin() throws Exception {
        String username = phone();
        UUID party = UUID.randomUUID();
        String agent = agentLogins.create(username, null, "Amina Agent", TENANT, party);
        String customer = customerAccounts.create(username, null, "Amina Agent", TENANT, party);

        assertThat(customer).isEqualTo(agent);
        assertThat(workspaces(agent)).containsExactly("agent", "customer");
    }

    @Test
    void someoneElsesLoginIsNeverTakenOver() {
        String username = phone();
        agentLogins.create(username, null, "Amina Agent", TENANT, UUID.randomUUID());

        assertThatThrownBy(() -> customerAccounts.create(username, null, "Another Person", TENANT, UUID.randomUUID()))
            .isInstanceOf(PortalAccessRefusedException.class).hasMessageContaining("someone else");
        assertThatThrownBy(() -> agentLogins.create(username, null, "Another Person", TENANT, UUID.randomUUID()))
            .isInstanceOf(InvalidAgentStateException.class);
    }

    @Test
    void aStaffLoginIsNeverJoined() {
        String username = "staff.u10." + UUID.randomUUID().toString().substring(0, 6);
        staffLogins.create(new StaffLogins.NewLogin(username, "Neema", "Staff", null, TENANT, "DSM"));

        assertThatThrownBy(() -> customerAccounts.create(username, null, "Neema Staff", TENANT, UUID.randomUUID()))
            .isInstanceOf(PortalAccessRefusedException.class);
    }

    @Test
    void closingTheAgentWorkspaceKeepsTheirPortalButSignsThemOut() throws Exception {
        String username = phone();
        UUID party = UUID.randomUUID();
        String id = agentLogins.create(username, null, "Amina Agent", TENANT, party);
        customerAccounts.create(username, null, "Amina Agent", TENANT, party);
        // A sign-in's record carries the login's STORED username (+255..., 2026-12-02), as a real one does.
        String signedInAs = tz.co.nlolo.lifeplatform.login.api.PhoneUsernames.canonical(username);
        jdbc.update("INSERT INTO public.oauth2_authorization (id, registered_client_id, principal_name,"
            + " authorization_grant_type) VALUES (?, 'console', ?, 'authorization_code')", UUID.randomUUID().toString(),
            signedInAs);

        agentLogins.setEnabled(id, false);

        assertThat(workspaces(id)).containsExactly("customer");
        assertThat(row(id)).containsEntry("active", true);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM public.oauth2_authorization WHERE principal_name = ?",
            Integer.class, signedInAs)).isZero();
    }

    @Test
    void closingTheLastWorkspaceClosesTheLoginAndRestoringOpensIt() throws Exception {
        String id = customerAccounts.create(phone(), null, "Juma Client", TENANT, UUID.randomUUID());

        customerAccounts.setEnabled(id, false);
        assertThat(workspaces(id)).isEmpty();
        assertThat(row(id)).containsEntry("active", false);

        customerAccounts.setEnabled(id, true);
        assertThat(workspaces(id)).containsExactly("customer");
        assertThat(row(id)).containsEntry("active", true);
    }

    @Test
    void aTemporaryPasswordMustBeChanged() {
        String id = agentLogins.create(phone(), null, "Amina Agent", TENANT, UUID.randomUUID());
        agentLogins.setTemporaryPassword(id, "Temp-Pass-123");

        assertThat(row(id)).containsEntry("must_change_password", true);
        assertThat((String) row(id).get("password_hash")).startsWith("{bcrypt}");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM login.password_history WHERE account_id = ?::uuid",
            Integer.class, id)).isEqualTo(1);
    }

    @Test
    void anyLoginHoldsReadsTheWorkspaces() {
        assertThat(logins.anyLoginHolds("regulator")).isFalse();
    }
}
