package tz.co.nlolo.lifeplatform.omnichannel.infrastructure;

import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.OwnSignIn;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;
import tz.co.nlolo.lifeplatform.omnichannel.application.ResetLogins;

import java.util.Optional;
import java.util.UUID;

/**
 * The logins /reset may reach, in our own sign-in (2026-12-01, ticket 08; replaces AuthentikResetLogins): an open
 * agent or customer login whose username is the phone, never staff, with its party. The recovery link is the sign-in's
 * own: on the console's address, once, for 15 minutes.
 */
@Component
@OwnSignIn.InUse
class OwnResetLogins implements ResetLogins {

    private final LoginAdministration logins;

    OwnResetLogins(LoginAdministration logins) {
        this.logins = logins;
    }

    @Override
    public Optional<ResetLogin> find(String phone) {
        return logins.findResettable(phone).map(r -> new ResetLogin(r.loginId(), r.partyId()));
    }

    @Override
    public String recoveryLink(UUID userId) {
        return logins.recoveryLink(userId);
    }
}
