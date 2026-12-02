package tz.co.nlolo.lifeplatform.omnichannel.infrastructure;

import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.login.api.SignInCodeTexts;
import tz.co.nlolo.lifeplatform.omnichannel.application.StaffSignInCodes;

import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Our own sign-in's staff code goes out through the same rules as before (2026-12-01, ticket 06): StaffSignInCodes
 * holds the phone (staff record first, then the login's), the language, the editable STAFF_SIGN_IN_CODE wording and the
 * caps. What changed is only who asks: the sign-in, in process, instead of Authentik's webhook.
 */
@Component
class OwnSignInCodeTexts implements SignInCodeTexts {

    private final StaffSignInCodes codes;

    OwnSignInCodeTexts(StaffSignInCodes codes) {
        this.codes = codes;
    }

    @Override
    public Sent send(UUID tenantId, UUID accountId, UUID partyId, String code, String loginPhone) {
        return inTenant(tenantId, () -> {
            Answer answer = Answer.valueOf(codes.send(accountId, partyId, code, loginPhone).name());
            String ending = codes.phoneFor(accountId, partyId, loginPhone)
                // Digits only: the code page shows these two inside markup (security audit 2026-12-02).
                .map(phone -> phone.replaceAll("\\D", ""))
                .map(digits -> digits.length() >= 2 ? digits.substring(digits.length() - 2) : digits).orElse(null);
            return new Sent(answer, answer == Answer.SENT ? ending : null);
        });
    }

    @Override
    public Optional<Answer> refusal(UUID tenantId, UUID accountId, UUID partyId, String loginPhone) {
        return inTenant(tenantId, () -> codes.refusal(accountId, partyId, loginPhone).map(r -> Answer.valueOf(r.name())));
    }

    /** Every lookup is held to the person's own tenant, as the webhook did. */
    private static <T> T inTenant(UUID tenantId, Supplier<T> work) {
        UUID before = TenantContext.getOrNull();
        TenantContext.set(tenantId);
        try {
            return work.get();
        } finally {
            if (before != null) TenantContext.set(before); else TenantContext.clear();
        }
    }
}
