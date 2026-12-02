package tz.co.nlolo.lifeplatform;

import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Profile;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** The prod profile refuses to boot on a dev placeholder (2026-10-13, deployment pilot design §5). */
class ProductionSettingsGuardTest {

    private static Map<String, String> realLooking() {
        Map<String, String> s = new HashMap<>();
        s.put("spring.datasource.password", "Zq8-real-db-password");
        s.put("minio.access-key", "platform-docs");
        s.put("minio.secret-key", "Lk2-real-object-store-secret");
        s.put("mobile-money.callback-hmac-secret", "Hm4-real-hmac-secret");
        s.put("communication.sms-gateway.live", "true");
        s.put("communication.sms-gateway.authorization", "Basic cmVhbA==");
        s.put("app.portal.url", "https://portal.example.tz/customers");
        // The reset page (Authentik cut-over, ticket 10) always needs these, whether or not the quote link is on.
        s.put("app.public-quote.turnstile.enabled", "true");
        s.put("app.public-quote.turnstile.secret", "0x4AAAAAAA-real-turnstile-secret");
        s.put("app.public-quote.visit-secret", "a-real-visit-secret-of-at-least-32-characters");
        s.put("app.public-quote.tenant-id", "6f1d2c34-5a6b-4c7d-8e9f-0a1b2c3d4e5f");
        s.put("app.support-phone", "+255 22 000 0000");
        s.put("app.staff-sign-in-code.enabled", "true");
        // Our own sign-in (2026-12-01).
        s.put("app.login.key-encryption-key", "Lk7-real-key-encryption-key");
        s.put("app.login.issuer", "https://app.example.tz");
        return s;
    }

    /** 2026-12-01, our own sign-in: the key that encrypts the token-signing keys must be a real secret. */
    @Test
    void theDevKeyEncryptionKeyOrNoneIsRefused() {
        Map<String, String> s = realLooking();
        s.put("app.login.key-encryption-key", "dev-only-login-key-encryption-key");
        assertThat(ProductionSettingsGuard.problems(s::get)).containsExactly(
            "app.login.key-encryption-key still holds the dev value");
        s.remove("app.login.key-encryption-key");
        assertThat(ProductionSettingsGuard.problems(s::get)).containsExactly("app.login.key-encryption-key is not set");
    }

    /** 2026-12-01, ticket 11: the dev-only token endpoint (seed scripts, e2e) never runs in production. */
    @Test
    void theDevTokenEndpointSwitchedOnIsRefused() {
        Map<String, String> s = realLooking();
        s.put("app.login.dev-tokens", "true");
        assertThat(ProductionSettingsGuard.problems(s::get)).containsExactly(
            "app.login.dev-tokens is on (LOGIN_DEV_TOKENS: a dev-only way to get tokens)");
    }

    @Test
    void ourOwnIssuerMustBeHttps() {
        Map<String, String> s = realLooking();
        s.put("app.login.issuer", "http://app.example.tz");
        assertThat(ProductionSettingsGuard.problems(s::get)).hasSize(1);
    }

    /** 2026-11-14: staff consoles move money; production never signs staff in on a password alone. */
    @Test
    void theStaffSignInCodeSwitchedOffOrMissingIsRefused() {
        Map<String, String> s = realLooking();
        s.put("app.staff-sign-in-code.enabled", "false");
        assertThat(ProductionSettingsGuard.problems(s::get)).containsExactly(
            "app.staff-sign-in-code.enabled is off (STAFF_SIGN_IN_CODE: staff must get a sign-in code)");
        s.remove("app.staff-sign-in-code.enabled");
        assertThat(ProductionSettingsGuard.problems(s::get)).hasSize(1);
    }


    @Test
    void realLookingSettingsPass() {
        assertThat(ProductionSettingsGuard.problems(realLooking()::get)).isEmpty();
    }

    @Test
    void eachDevPlaceholderIsNamed() {
        Map<String, String> s = realLooking();
        s.put("spring.datasource.password", "devapppassword");
        s.put("minio.secret-key", "minioadmin");
        s.put("mobile-money.callback-hmac-secret", "dev-only-placeholder-secret");
        assertThat(ProductionSettingsGuard.problems(s::get)).containsExactlyInAnyOrder(
            "spring.datasource.password still holds the dev value",
            "minio.secret-key still holds the dev value",
            "mobile-money.callback-hmac-secret still holds the dev value");
    }

    @Test
    void missingValuesLiveSmsWithoutCredentialsAndPlainHttpAreRefused() {
        Map<String, String> s = realLooking();
        s.remove("spring.datasource.password");
        s.remove("app.support-phone");
        s.put("communication.sms-gateway.authorization", "");
        s.put("app.login.issuer", "http://localhost:5173");
        s.put("app.portal.url", "http://localhost:5173/customers");
        assertThat(ProductionSettingsGuard.problems(s::get)).containsExactlyInAnyOrder(
            "spring.datasource.password is not set",
            "app.support-phone is not set (SUPPORT_PHONE: the number the password-changed text gives)",
            "communication.sms-gateway.live is true but communication.sms-gateway.authorization is empty",
            "app.login.issuer must be an https:// address",
            "app.portal.url must be an https:// address");
    }

    /**
     * The reset page (Authentik cut-over, ticket 10): agents and customers reset a forgotten password at /reset, which
     * checks visitors with Turnstile, signs their visit, and works in the insurer's tenant -- always, so these settings
     * are needed whether or not the public quote link is on.
     */
    @Test
    void theResetPageNeedsRealVisitorChecksAndTheInsurerEvenWithTheQuoteLinkOff() {
        Map<String, String> s = realLooking();
        s.put("app.public-quote.enabled", "false");
        s.put("app.public-quote.turnstile.secret", "1x0000000000000000000000000000000AA");
        s.put("app.public-quote.visit-secret", "short");
        s.put("app.public-quote.tenant-id", "11111111-1111-1111-1111-111111111111");
        s.put("app.public-quote.turnstile.enabled", "false");
        assertThat(ProductionSettingsGuard.problems(s::get)).containsExactlyInAnyOrder(
            "app.public-quote.turnstile.secret is a Cloudflare test secret or empty (TURNSTILE_SECRET: /reset and the"
                + " quote link check visitors with it)",
            "app.public-quote.turnstile.enabled is off (/reset and the quote link must check visitors)",
            "app.public-quote.visit-secret must be at least 32 characters (PUBLIC_VISIT_SECRET)",
            "app.public-quote.tenant-id must name this deployment's insurer (PUBLIC_QUOTE_TENANT_ID)");

        s.remove("app.public-quote.turnstile.secret");
        s.remove("app.public-quote.visit-secret");
        s.remove("app.public-quote.tenant-id");
        s.remove("app.public-quote.turnstile.enabled");
        assertThat(ProductionSettingsGuard.problems(s::get)).hasSize(4);
    }


    /** Our own sign-in's issuer is the console's address alone: the console uses its origin, and iss must match it. */
    @Test
    void anIssuerWithAPathOrATrailingSlashIsRefused() {
        Map<String, String> s = realLooking();
        s.put("app.login.issuer", "https://app.example.tz/");
        assertThat(ProductionSettingsGuard.problems(s::get)).containsExactly(
            "app.login.issuer must be the console's address alone, like https://app.example.tz (LOGIN_ISSUER)");
        s.put("app.login.issuer", "https://app.example.tz/login");
        assertThat(ProductionSettingsGuard.problems(s::get)).hasSize(1);
    }

    @Test
    void theGuardOnlyExistsUnderTheProdProfile() {
        assertThat(ProductionSettingsGuard.class.getAnnotation(Profile.class).value()).containsExactly("prod");
    }
}
