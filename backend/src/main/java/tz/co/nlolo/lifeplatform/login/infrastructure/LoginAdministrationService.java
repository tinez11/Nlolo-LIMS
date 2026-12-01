package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;

import java.util.Optional;
import java.util.UUID;

/**
 * {@link LoginAdministration} over {@code login.account} (2026-12-01).
 *
 * <p>Closing a login ends everything it holds at once: its refresh tokens (the authorizations are deleted, so the next
 * refresh fails), its sign-in sessions, and no new token is issued for it (the token claims refuse a closed login).
 * An access token already handed out lives out its 5 minutes.
 */
@Service
class LoginAdministrationService implements LoginAdministration {

    private final JdbcClient jdbc;
    private final LoginAccounts accounts;
    private final Passwords passwords;
    private final SessionRegistry sessions;

    LoginAdministrationService(JdbcClient jdbc, LoginAccounts accounts, Passwords passwords, SessionRegistry sessions) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.passwords = passwords;
        this.sessions = sessions;
    }

    @Override
    @Transactional
    public UUID create(NewLogin login) {
        UUID id = UUID.randomUUID();
        try {
            jdbc.sql("""
                    INSERT INTO login.account (account_id, username, active, must_change_password, workspaces, tenant_id,
                        party_id, home_branch, job_roles, display_name, phone)
                    VALUES (:id, :username, true, :mustChange, :workspaces, :tenant, :party, :branch, :jobRoles, :name,
                        :phone)""")
                .param("id", id)
                .param("username", login.username().strip())
                .param("mustChange", login.mustChangePassword())
                .param("workspaces", login.workspaces().toArray(String[]::new))
                .param("tenant", login.tenantId())
                .param("party", login.partyId())
                .param("branch", login.homeBranch())
                .param("jobRoles", (login.jobRoles() == null ? java.util.List.<String>of() : login.jobRoles())
                    .toArray(String[]::new))
                .param("name", login.displayName())
                .param("phone", login.phone())
                .update();
        } catch (DuplicateKeyException e) {
            throw new UsernameTaken(login.username());
        }
        if (login.password() != null) passwords.set(id, login.password(), login.mustChangePassword());
        return id;
    }

    @Override
    @Transactional
    public void setTemporaryPassword(UUID loginId, String password) {
        accounts.findById(loginId).orElseThrow(() -> new NoSuchLogin(loginId));
        passwords.set(loginId, password, true);
    }

    @Override
    @Transactional
    public void setActive(UUID loginId, boolean active) {
        LoginAccounts.LoginAccount account = accounts.findById(loginId).orElseThrow(() -> new NoSuchLogin(loginId));
        jdbc.sql("UPDATE login.account SET active = :active, updated_at = now() WHERE account_id = :id")
            .param("active", active).param("id", loginId).update();
        if (!active) endEverything(account.username());
    }

    @Override
    public boolean anyLoginHolds(String workspace) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM login.account WHERE :ws = ANY (workspaces))")
            .param("ws", workspace).query(Boolean.class).single();
    }

    @Override
    public Optional<UUID> findByUsername(String username) {
        return accounts.findByUsername(username).map(LoginAccounts.LoginAccount::accountId);
    }

    /** The person's refresh tokens and sign-in sessions end now. */
    void endEverything(String username) {
        jdbc.sql("DELETE FROM public.oauth2_authorization WHERE lower(principal_name) = lower(:username)")
            .param("username", username).update();
        for (Object principal : sessions.getAllPrincipals()) {
            if (principal instanceof UserDetails user && user.getUsername().equalsIgnoreCase(username)) {
                sessions.getAllSessions(principal, false).forEach(org.springframework.security.core.session.SessionInformation::expireNow);
            }
        }
    }
}
