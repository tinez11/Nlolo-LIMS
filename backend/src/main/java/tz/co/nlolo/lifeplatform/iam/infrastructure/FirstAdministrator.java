package tz.co.nlolo.lifeplatform.iam.infrastructure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.iam.application.BuiltInRoles;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;

import java.util.List;
import java.util.UUID;

/**
 * The first administrator (2026-12-01, the user's decision for our own sign-in): before the first start on a new
 * server, whoever installs it sets {@code FIRST_ADMIN_PASSWORD} and {@code FIRST_ADMIN_PHONE}. On a start with no staff
 * login at all, {@code platform.admin} is created with that password -- not a one-time one, the person chose it -- and
 * that phone, which the texted sign-in code goes to. So the first sign-in is that password plus the code.
 *
 * <p>From then on the two settings are never read again: once any staff login exists, this does nothing, so leaving
 * them in the settings file can't create or reset an administrator later. In production a start with no staff login
 * and either setting missing is refused, rather than coming up with nobody able to sign in.
 *
 * <p>The administrator carries every built-in job role, as {@code add-user.sh --roles ALL} gave it under Authentik;
 * they are imported into the platform's own roles at the first sign-in (AccessService) and managed there afterwards.
 * Not {@code staff.admin}: that is a dev test user's name, and smoke.sh fails a release where one exists.
 */
@Component
class FirstAdministrator implements ApplicationRunner {

    static final String USERNAME = "platform.admin";

    private static final Logger log = LoggerFactory.getLogger(FirstAdministrator.class);

    private final LoginAdministration logins;
    private final Environment environment;
    private final String password;
    private final String phone;
    private final String homeBranch;
    private final String tenantId;

    FirstAdministrator(LoginAdministration logins, Environment environment,
                       @Value("${app.login.first-admin.password:}") String password,
                       @Value("${app.login.first-admin.phone:}") String phone,
                       @Value("${app.login.first-admin.home-branch:DSM}") String homeBranch,
                       @Value("${app.login.first-admin.tenant-id:}") String tenantId) {
        this.logins = logins;
        this.environment = environment;
        this.password = password;
        this.phone = phone;
        this.homeBranch = homeBranch;
        this.tenantId = tenantId;
    }

    @Override
    public void run(ApplicationArguments args) {
        boolean production = environment.acceptsProfiles(Profiles.of("prod"));
        // Outside production, and with no first-administrator password set, there is nothing to do and nothing is
        // asked of the database: dev has its own logins (scripts/dev-logins.sql) and the test suites mostly run with
        // no login tables at all (2026-12-01, ticket 11, when our own sign-in became the default).
        if (!production && password.isBlank()) return;
        if (logins.anyLoginHolds("staff")) return;
        if (password.isBlank() || phone.isBlank() || tenantId.isBlank()) {
            String missing = "No staff login exists yet, and FIRST_ADMIN_PASSWORD, FIRST_ADMIN_PHONE and "
                + "PLATFORM_TENANT_ID are needed to create the first administrator";
            if (production) throw new IllegalStateException(missing + ". Set them and start again.");
            log.info("{} -- skipped (not production).", missing);
            return;
        }
        // The same length rule as every password a person chooses (Passwords: bcrypt reads only 72 bytes).
        if (password.length() < 8 || password.length() > 64
                || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 72) {
            throw new IllegalStateException("FIRST_ADMIN_PASSWORD must be 8 to 64 characters");
        }
        logins.create(new LoginAdministration.NewLogin(USERNAME, "Platform Admin", UUID.fromString(tenantId),
            List.of("staff"), null, homeBranch, BuiltInRoles.ALL.stream().map(BuiltInRoles.Definition::code).toList(),
            phone.strip(), password, false));
        log.info("Created the first administrator, {}: sign in with FIRST_ADMIN_PASSWORD and the code texted to "
            + "FIRST_ADMIN_PHONE. Those two settings are not read again.", USERNAME);
    }
}
