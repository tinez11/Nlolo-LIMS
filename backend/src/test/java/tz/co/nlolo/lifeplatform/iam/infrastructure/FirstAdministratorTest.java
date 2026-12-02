package tz.co.nlolo.lifeplatform.iam.infrastructure;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import tz.co.nlolo.lifeplatform.login.api.LoginAdministration;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The first administrator (2026-12-01, the user's decision): made once from FIRST_ADMIN_PASSWORD and FIRST_ADMIN_PHONE
 * on a start with no staff login, with that password as their own (no forced change), never again afterwards, and in
 * production not left out silently.
 */
class FirstAdministratorTest {

    private static final String TENANT = "6f1d2c34-5a6b-4c7d-8e9f-0a1b2c3d4e5f";

    /** Records what it was asked to create; holds the staff workspace once anything was created. */
    static final class FakeLogins implements LoginAdministration {
        final List<NewLogin> created = new ArrayList<>();
        boolean staffExists;

        @Override public UUID create(NewLogin login) { created.add(login); staffExists = true; return UUID.randomUUID(); }
        @Override public void setTemporaryPassword(UUID loginId, String password) {}
        @Override public void setActive(UUID loginId, boolean active) {}
        @Override public UUID grantWorkspace(String w, String u, String n, UUID t, UUID p) { return UUID.randomUUID(); }
        @Override public void restoreWorkspace(UUID loginId, String workspace) {}
        @Override public void revokeWorkspace(UUID loginId, String workspace) {}
        @Override public Optional<Resettable> findResettable(String username) { return Optional.empty(); }
        @Override public String recoveryLink(UUID loginId) { return ""; }
        @Override public boolean anyLoginHolds(String workspace) { return staffExists; }
        @Override public Optional<UUID> findByUsername(String username) { return Optional.empty(); }
    }

    private static FirstAdministrator runner(FakeLogins logins, String profile, String password, String phone) {
        MockEnvironment environment = new MockEnvironment();
        if (profile != null) environment.setActiveProfiles(profile);
        return new FirstAdministrator(logins, environment, password, phone, "DSM", TENANT);
    }

    @Test
    void theFirstStartMakesPlatformAdminWithTheGivenPasswordAndPhone() {
        FakeLogins logins = new FakeLogins();
        runner(logins, "prod", "Their-Own-Password-1", "+255700000001").run(null);

        assertThat(logins.created).hasSize(1);
        LoginAdministration.NewLogin admin = logins.created.get(0);
        assertThat(admin.username()).isEqualTo("platform.admin");
        assertThat(admin.password()).isEqualTo("Their-Own-Password-1");
        assertThat(admin.mustChangePassword()).isFalse();
        assertThat(admin.phone()).isEqualTo("+255700000001");
        assertThat(admin.workspaces()).containsExactly("staff");
        assertThat(admin.tenantId()).isEqualTo(UUID.fromString(TENANT));
        assertThat(admin.jobRoles()).contains("ADMIN");
    }

    @Test
    void onceAStaffLoginExistsTheSettingsAreNeverReadAgain() {
        FakeLogins logins = new FakeLogins();
        logins.staffExists = true;
        runner(logins, "prod", "Another-Password-2", "+255700000002").run(null);

        assertThat(logins.created).isEmpty();
    }

    @Test
    void productionRefusesAFirstStartWithoutThem() {
        FakeLogins logins = new FakeLogins();

        assertThatThrownBy(() -> runner(logins, "prod", "", "+255700000001").run(null))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("FIRST_ADMIN_PASSWORD");
        assertThatThrownBy(() -> runner(logins, "prod", "Their-Own-Password-1", "").run(null))
            .isInstanceOf(IllegalStateException.class);
        assertThat(logins.created).isEmpty();
    }

    @Test
    void devSkipsQuietlyWithoutThem() {
        FakeLogins logins = new FakeLogins();
        runner(logins, null, "", "").run(null);

        assertThat(logins.created).isEmpty();
    }

    @Test
    void aShortPasswordIsRefused() {
        assertThatThrownBy(() -> runner(new FakeLogins(), "prod", "short", "+255700000001").run(null))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("8 to 64 characters");
    }

    /** Security audit 2026-12-02: bcrypt reads only 72 bytes, so the first password is held to the same 64. */
    @Test
    void aPasswordTooLongForTheHashIsRefused() {
        assertThatThrownBy(() -> runner(new FakeLogins(), "prod", "a".repeat(65), "+255700000001").run(null))
            .isInstanceOf(IllegalStateException.class).hasMessageContaining("8 to 64 characters");
    }
}
