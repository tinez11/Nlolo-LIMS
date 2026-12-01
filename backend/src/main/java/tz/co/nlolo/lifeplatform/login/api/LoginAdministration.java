package tz.co.nlolo.lifeplatform.login.api;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Managing logins from the rest of the platform (2026-12-01, our own sign-in): the staff Users screen, the agent page
 * and the customer portal invite all come through here. The login module keeps the password and the sign-in; what a
 * person may do once signed in stays with the module that grants it.
 */
public interface LoginAdministration {

    /** A login to create. {@code password} null means none yet: the person can't sign in until one is issued. */
    record NewLogin(String username, String displayName, UUID tenantId, List<String> workspaces, UUID partyId,
                    String homeBranch, List<String> jobRoles, String phone, String password,
                    boolean mustChangePassword) {}

    /** The username is already a login's. */
    class UsernameTaken extends RuntimeException {
        public UsernameTaken(String username) {
            super("A login named " + username + " already exists");
        }
    }

    /** No login with that id. */
    class NoSuchLogin extends RuntimeException {
        public NoSuchLogin(UUID id) {
            super("No login " + id);
        }
    }

    /** Creates the login; returns its id, which every token names as {@code sub}. */
    UUID create(NewLogin login);

    /** A one-time password: the person must choose their own at the next sign-in. */
    void setTemporaryPassword(UUID loginId, String password);

    /** Opens or closes a login. Closing ends its refresh tokens and sign-in sessions at once. */
    void setActive(UUID loginId, boolean active);

    /**
     * Gives a person a workspace (agent or customer), on ONE login per person (2026-11-19, decision U10 kept): a new
     * login with no password yet, or the same person's existing login -- the username's login whose {@code party_id}
     * is this party -- which gains the workspace and is opened. Anyone else's login is never taken over: that is
     * {@link UsernameTaken}. Returns the login's id.
     */
    UUID grantWorkspace(String workspace, String username, String displayName, UUID tenantId, UUID partyId);

    /** Gives an existing login a workspace back, and opens it. */
    void restoreWorkspace(UUID loginId, String workspace);

    /**
     * Takes a workspace away and signs the person out everywhere (refresh tokens and sign-in sessions end). A login
     * left with no workspace is closed; one that keeps another (their portal access, say) stays open.
     */
    void revokeWorkspace(UUID loginId, String workspace);

    /** A login the public reset page may reach, and the party it belongs to. */
    record Resettable(UUID loginId, UUID partyId) {}

    /**
     * The login /reset may reach for this username (an agent's or customer's phone): open, holding the agent or
     * customer workspace, never staff (staff can't reset their own password), and with a party. Empty for anything else.
     */
    Optional<Resettable> findResettable(String username);

    /** A link that lets the person choose a new password: works once, for 15 minutes; never texted, only followed. */
    String recoveryLink(UUID loginId);

    /** Whether any login holds this workspace, open or closed. */
    boolean anyLoginHolds(String workspace);

    /** The login with this username, if any. */
    Optional<UUID> findByUsername(String username);
}
