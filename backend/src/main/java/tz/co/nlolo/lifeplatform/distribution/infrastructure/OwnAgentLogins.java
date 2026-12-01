package tz.co.nlolo.lifeplatform.distribution.infrastructure;

import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.OwnSignIn;
import tz.co.nlolo.lifeplatform.distribution.api.InvalidAgentStateException;
import tz.co.nlolo.lifeplatform.distribution.application.AgentLogins;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;

import java.util.UUID;

/**
 * Agent logins in our own sign-in (2026-12-01, ticket 04 of .scratch/own-java-login; replaces AuthentikAgentLogins):
 * the {@code agent} workspace on the person's one login, which their portal access may share. The id returned and
 * passed back is the login's id, the token's {@code sub}.
 */
@Component
@OwnSignIn.InUse
class OwnAgentLogins implements AgentLogins {

    private static final String WORKSPACE = "agent";

    private final LoginAdministration logins;

    OwnAgentLogins(LoginAdministration logins) {
        this.logins = logins;
    }

    @Override
    public String create(String username, String email, String displayName, UUID tenantId, UUID partyId) {
        try {
            return logins.grantWorkspace(WORKSPACE, username, displayName, tenantId, partyId).toString();
        } catch (LoginAdministration.UsernameTaken e) {
            throw new InvalidAgentStateException("An agent login named " + username + " already exists for someone else."
                + " Correct the agent's phone number, or ask IT to look at that login.");
        }
    }

    /** Email is never a channel here: an agent with no phone is handed a temporary password instead. */
    @Override
    public void sendSetPasswordLink(String userId) {
        throw new InvalidAgentStateException("Emailed set-your-password links are not available. Record the agent's"
            + " phone number, or hand them a temporary password.");
    }

    @Override
    public void setTemporaryPassword(String userId, String password) {
        try {
            logins.setTemporaryPassword(UUID.fromString(userId), password);
        } catch (LoginAdministration.NoSuchLogin e) {
            throw new InvalidAgentStateException("This agent has no login yet.");
        }
    }

    @Override
    public void setEnabled(String userId, boolean enabled) {
        try {
            if (enabled) {
                logins.restoreWorkspace(UUID.fromString(userId), WORKSPACE);
            } else {
                // The agent workspace goes, not the person's login: their portal access stays.
                logins.revokeWorkspace(UUID.fromString(userId), WORKSPACE);
            }
        } catch (LoginAdministration.NoSuchLogin e) {
            throw new InvalidAgentStateException("This agent has no login yet.");
        }
    }
}
