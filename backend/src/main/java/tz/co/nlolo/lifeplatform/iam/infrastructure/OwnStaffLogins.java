package tz.co.nlolo.lifeplatform.iam.infrastructure;

import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.OwnSignIn;
import tz.co.nlolo.lifeplatform.iam.api.AccessChangeRefusedException;
import tz.co.nlolo.lifeplatform.iam.application.StaffLogins;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;

import java.util.List;
import java.util.UUID;

import static tz.co.nlolo.lifeplatform.iam.api.AccessChangeRefusedException.Reason.LOGIN_PROVIDER;
import static tz.co.nlolo.lifeplatform.iam.api.AccessChangeRefusedException.Reason.USERNAME_TAKEN;

/**
 * Staff logins in our own sign-in (2026-12-01, ticket 03 of .scratch/own-java-login; replaces AuthentikStaffLogins).
 *
 * <p>As before: no job roles are written to the login (the platform holds them), the login opens the staff workspace
 * and carries the tenant and home branch, a staff login never joins another account (decision U10), and a new login has
 * no password until an administrator issues a temporary one, which the person must replace at their first sign-in.
 */
@Component
@OwnSignIn.InUse
class OwnStaffLogins implements StaffLogins {

    private final LoginAdministration logins;

    OwnStaffLogins(LoginAdministration logins) {
        this.logins = logins;
    }

    @Override
    public UUID create(NewLogin login) {
        try {
            return logins.create(new LoginAdministration.NewLogin(login.username(),
                (login.firstName() + " " + login.lastName()).strip(), login.tenantId(), List.of("staff"), null,
                login.homeBranch(), List.of(), null, null, true));
        } catch (LoginAdministration.UsernameTaken e) {
            throw new AccessChangeRefusedException(USERNAME_TAKEN,
                "A login named " + login.username() + " already exists. Choose another.");
        }
    }

    /** Email is never a channel here, so there is no emailed link: the Users screen issues a temporary password. */
    @Override
    public void sendSetPasswordLink(UUID userId) {
        throw new AccessChangeRefusedException(LOGIN_PROVIDER,
            "Emailed set-your-password links are not available. Issue a temporary password instead.");
    }

    @Override
    public void setTemporaryPassword(UUID userId, String password) {
        try {
            logins.setTemporaryPassword(userId, password);
        } catch (LoginAdministration.NoSuchLogin e) {
            throw noLogin();
        }
    }

    @Override
    public void setEnabled(UUID userId, boolean enabled) {
        try {
            logins.setActive(userId, enabled);
        } catch (LoginAdministration.NoSuchLogin e) {
            throw noLogin();
        }
    }

    private static AccessChangeRefusedException noLogin() {
        return new AccessChangeRefusedException(LOGIN_PROVIDER,
            "This person has no login yet. Nothing was changed on the platform.");
    }
}
