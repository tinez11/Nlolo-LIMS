package tz.co.nlolo.lifeplatform.login;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import tz.co.nlolo.lifeplatform.MigrationTestSupport;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Row-level security on {@code login.account} (2026-12-02, login V5), queried as the restricted app_role the backend
 * really connects as -- never the superuser, which skips row-level security and would prove nothing.
 *
 * <p>With no tenant set (the sign-in pages, the token endpoint) every login is visible, or nobody could sign in. With a
 * tenant set (any API request) only that tenant's logins are, and a login for another tenant can't be written.
 */
@Testcontainers
class LoginAccountRlsIntegrationTest {

    @Container
    static PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16");

    private static final String TENANT_A = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
    private static final String TENANT_B = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";

    @BeforeAll
    static void migrateAndSeed() throws Exception {
        MigrationTestSupport.applyMigration(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword(),
            "db-migrations/login/V1__login.sql", "db-migrations/login/V2__password_history.sql",
            "db-migrations/login/V3__sign_in_events.sql", "db-migrations/login/V4__recovery_links.sql",
            "db-migrations/login/V5__account_rls.sql");
        try (Connection c = superuser(); Statement s = c.createStatement()) {
            s.execute("INSERT INTO login.account (username, tenant_id, display_name) VALUES ('asha.a', '" + TENANT_A
                + "', 'Asha'), ('baraka.b', '" + TENANT_B + "', 'Baraka')");
        }
    }

    private static Connection superuser() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
    }

    /** As app_role, with {@code tenant} set (or none): the usernames visible. */
    private static List<String> visible(String tenant) throws SQLException {
        try (Connection c = superuser(); Statement s = c.createStatement()) {
            s.execute("SET ROLE app_role");
            if (tenant == null) s.execute("RESET app.current_tenant_id");
            else s.execute("SET app.current_tenant_id = '" + tenant + "'");
            List<String> names = new ArrayList<>();
            try (ResultSet rows = s.executeQuery("SELECT username FROM login.account ORDER BY username")) {
                while (rows.next()) names.add(rows.getString(1));
            }
            return names;
        }
    }

    @Test
    void theSignInSeesEveryLogin() throws Exception {
        assertThat(visible(null)).containsExactly("asha.a", "baraka.b");
    }

    @Test
    void aTenantsRequestSeesOnlyItsOwnLogins() throws Exception {
        assertThat(visible(TENANT_A)).containsExactly("asha.a");
        assertThat(visible(TENANT_B)).containsExactly("baraka.b");
    }

    @Test
    void aTenantCannotWriteALoginForAnother() throws Exception {
        try (Connection c = superuser(); Statement s = c.createStatement()) {
            s.execute("SET ROLE app_role");
            s.execute("SET app.current_tenant_id = '" + TENANT_A + "'");
            assertThatThrownBy(() -> s.execute("INSERT INTO login.account (username, tenant_id, display_name)"
                + " VALUES ('intruder', '" + TENANT_B + "', 'X')"))
                .isInstanceOf(SQLException.class).hasMessageContaining("row-level security");
            // Another tenant's login is invisible, so it can't be changed either.
            assertThat(s.executeUpdate("UPDATE login.account SET display_name = 'changed' WHERE username = 'baraka.b'"))
                .isZero();
        }
    }

    @Test
    void aUsernameTakenInAnotherTenantIsStillRefused() throws Exception {
        try (Connection c = superuser(); Statement s = c.createStatement()) {
            s.execute("SET ROLE app_role");
            s.execute("SET app.current_tenant_id = '" + TENANT_A + "'");
            assertThatThrownBy(() -> s.execute("INSERT INTO login.account (username, tenant_id, display_name)"
                + " VALUES ('Baraka.B', '" + TENANT_A + "', 'Same name')"))
                .isInstanceOf(SQLException.class).hasMessageContaining("duplicate key");
        }
    }
}
