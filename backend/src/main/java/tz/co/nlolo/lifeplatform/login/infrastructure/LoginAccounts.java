package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The logins in {@code login.account} (2026-12-01). Usernames are matched case-insensitively, as the unique index
 * does.
 */
@Repository
public class LoginAccounts {

    /** A login as stored. {@code passwordHash} is null until a password is issued. */
    public record LoginAccount(UUID accountId, String username, String passwordHash, boolean active,
                               boolean mustChangePassword, List<String> workspaces, UUID tenantId, UUID partyId,
                               String homeBranch, List<String> jobRoles, String displayName, String phone) {}

    private static final String COLUMNS = """
        account_id, username, password_hash, active, must_change_password, workspaces, tenant_id, party_id,
        home_branch, job_roles, display_name, phone""";

    private final JdbcClient jdbc;

    public LoginAccounts(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** By username as typed: a phone number in any form a person writes it finds its login (PhoneUsernames). */
    public Optional<LoginAccount> findByUsername(String username) {
        if (username == null || username.isBlank()) return Optional.empty();
        return jdbc.sql("SELECT " + COLUMNS + " FROM login.account WHERE lower(username) = lower(:username)")
            .param("username", tz.co.nlolo.lifeplatform.login.api.PhoneUsernames.canonical(username))
            .query(LoginAccounts::map)
            .optional();
    }

    public Optional<LoginAccount> findById(UUID accountId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM login.account WHERE account_id = :id")
            .param("id", accountId)
            .query(LoginAccounts::map)
            .optional();
    }

    private static LoginAccount map(ResultSet rs, int row) throws SQLException {
        return new LoginAccount(
            rs.getObject("account_id", UUID.class),
            rs.getString("username"),
            rs.getString("password_hash"),
            rs.getBoolean("active"),
            rs.getBoolean("must_change_password"),
            strings(rs.getArray("workspaces")),
            rs.getObject("tenant_id", UUID.class),
            rs.getObject("party_id", UUID.class),
            rs.getString("home_branch"),
            strings(rs.getArray("job_roles")),
            rs.getString("display_name"),
            rs.getString("phone"));
    }

    private static List<String> strings(Array array) throws SQLException {
        if (array == null) return List.of();
        return Arrays.stream((Object[]) array.getArray()).map(String::valueOf).toList();
    }
}
