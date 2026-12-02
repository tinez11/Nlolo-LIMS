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
    private final SignInEvents events;
    private final RecoveryLinks recoveryLinks;

    LoginAdministrationService(JdbcClient jdbc, LoginAccounts accounts, Passwords passwords, SessionRegistry sessions,
                               SignInEvents events, RecoveryLinks recoveryLinks) {
        this.recoveryLinks = recoveryLinks;
        this.events = events;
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
                // A phone username is stored one way, whatever form it came in (PhoneUsernames).
                .param("username", tz.co.nlolo.lifeplatform.login.api.PhoneUsernames.canonical(login.username()))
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
        events.recordFor(loginId, active ? SignInEvents.Kind.OPENED : SignInEvents.Kind.CLOSED);
        if (!active) endEverything(account.username());
    }

    @Override
    @Transactional
    public UUID grantWorkspace(String workspace, String username, String displayName, UUID tenantId, UUID partyId) {
        Optional<LoginAccounts.LoginAccount> existing = accounts.findByUsername(username);
        if (existing.isEmpty()) {
            return create(new NewLogin(username, displayName, tenantId, java.util.List.of(workspace), partyId, null,
                java.util.List.of(), username, null, true));
        }
        LoginAccounts.LoginAccount account = existing.get();
        if (account.partyId() == null || !account.partyId().equals(partyId)) throw new UsernameTaken(username);
        addWorkspace(account.accountId(), workspace);
        return account.accountId();
    }

    @Override
    @Transactional
    public void restoreWorkspace(UUID loginId, String workspace) {
        accounts.findById(loginId).orElseThrow(() -> new NoSuchLogin(loginId));
        addWorkspace(loginId, workspace);
    }

    @Override
    @Transactional
    public void revokeWorkspace(UUID loginId, String workspace) {
        LoginAccounts.LoginAccount account = accounts.findById(loginId).orElseThrow(() -> new NoSuchLogin(loginId));
        jdbc.sql("""
                UPDATE login.account SET workspaces = array_remove(workspaces, :ws),
                    active = active AND cardinality(array_remove(workspaces, :ws)) > 0, updated_at = now()
                WHERE account_id = :id""")
            .param("ws", workspace).param("id", loginId).update();
        // Signed out everywhere either way: a token naming the workspace just taken away must not be renewed.
        endEverything(account.username());
    }

    private void addWorkspace(UUID loginId, String workspace) {
        jdbc.sql("""
                UPDATE login.account SET active = true, updated_at = now(),
                    workspaces = CASE WHEN :ws = ANY (workspaces) THEN workspaces ELSE array_append(workspaces, :ws) END
                WHERE account_id = :id""")
            .param("ws", workspace).param("id", loginId).update();
    }

    @Override
    public Optional<Resettable> findResettable(String username) {
        return accounts.findByUsername(username)
            .filter(LoginAccounts.LoginAccount::active)
            .filter(a -> !a.workspaces().contains("staff"))
            .filter(a -> a.workspaces().contains("agent") || a.workspaces().contains("customer"))
            .filter(a -> a.partyId() != null)
            .map(a -> new Resettable(a.accountId(), a.partyId()));
    }

    @Override
    public String recoveryLink(UUID loginId) {
        return recoveryLinks.issue(loginId);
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
        endAllBut(username, null);
    }

    /** Like {@link #endEverything}, but the sign-in session {@code keepSessionId} (this browser) stays. */
    void endAllBut(String username, String keepSessionId) {
        jdbc.sql("DELETE FROM public.oauth2_authorization WHERE lower(principal_name) = lower(:username)")
            .param("username", username).update();
        for (Object principal : sessions.getAllPrincipals()) {
            if (principal instanceof UserDetails user && user.getUsername().equalsIgnoreCase(username)) {
                sessions.getAllSessions(principal, false).stream()
                    .filter(s -> keepSessionId == null || !s.getSessionId().equals(keepSessionId))
                    .forEach(org.springframework.security.core.session.SessionInformation::expireNow);
            }
        }
    }
}
