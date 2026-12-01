package tz.co.nlolo.lifeplatform.omnichannel.infrastructure;

import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.OwnSignIn;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;
import tz.co.nlolo.lifeplatform.omnichannel.api.PortalAccessRefusedException;
import tz.co.nlolo.lifeplatform.omnichannel.application.CustomerAccounts;

import java.util.UUID;

/**
 * Customer portal logins in our own sign-in (2026-12-01, ticket 04 of .scratch/own-java-login; replaces
 * AuthentikCustomerAccounts): the {@code customer} workspace on the person's one login, which their agent login may
 * share. The id returned and passed back is the login's id, the token's {@code sub}.
 */
@Component
@OwnSignIn.InUse
class OwnCustomerAccounts implements CustomerAccounts {

    private static final String WORKSPACE = "customer";

    private final LoginAdministration logins;

    OwnCustomerAccounts(LoginAdministration logins) {
        this.logins = logins;
    }

    @Override
    public String create(String username, String email, String displayName, UUID tenantId, UUID partyId) {
        try {
            return logins.grantWorkspace(WORKSPACE, username, displayName, tenantId, partyId).toString();
        } catch (LoginAdministration.UsernameTaken e) {
            throw new PortalAccessRefusedException("A portal login named " + username + " already exists for someone"
                + " else. Correct the client's phone number, or ask IT to look at that login.", true);
        }
    }

    /** Email is never a channel here: the invite texts a temporary password, or hands it to staff. */
    @Override
    public void sendSetPasswordLink(String userId) {
        throw new PortalAccessRefusedException("Emailed set-your-password links are not available. Record the client's"
            + " phone number, or hand them a temporary password.");
    }

    @Override
    public void setTemporaryPassword(String userId, String password) {
        try {
            logins.setTemporaryPassword(UUID.fromString(userId), password);
        } catch (LoginAdministration.NoSuchLogin e) {
            throw new PortalAccessRefusedException("This client has no portal login yet.");
        }
    }

    @Override
    public void setEnabled(String userId, boolean enabled) {
        try {
            if (enabled) {
                logins.restoreWorkspace(UUID.fromString(userId), WORKSPACE);
            } else {
                // The customer workspace goes, not the person's login: their agent login stays.
                logins.revokeWorkspace(UUID.fromString(userId), WORKSPACE);
            }
        } catch (LoginAdministration.NoSuchLogin e) {
            throw new PortalAccessRefusedException("This client has no portal login yet.");
        }
    }
}
