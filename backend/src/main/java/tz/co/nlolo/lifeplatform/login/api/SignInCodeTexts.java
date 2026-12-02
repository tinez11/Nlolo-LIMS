package tz.co.nlolo.lifeplatform.login.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Texting someone their sign-in code (2026-12-01, ticket 06; every workspace since 2026-12-02, the user: "do the sms
 * otp for customers and agents"). The sign-in makes the code and checks it; whoever implements this -- the messaging
 * module, which holds the phones and languages (a staff member's on the staff record, an agent's or customer's on their
 * client record), the editable wording and the caps (5 an hour, 1 a minute) -- only sends it. Declared here so the
 * login module depends on nothing.
 */
public interface SignInCodeTexts {

    /** Texted; no phone to text; too many codes lately; or the gateway didn't take it. */
    enum Answer { SENT, NO_PHONE, TOO_MANY, NOT_SENT }

    /** What happened, and the last two digits of the number texted (shown on the page) when it was sent. */
    record Sent(Answer answer, String phoneEnding) {}

    /**
     * Texts {@code code} to the person signing in: the phone on their staff record, else on their client record
     * ({@code partyId}, an agent's or customer's), else {@code loginPhone}, the phone on the login itself.
     */
    Sent send(UUID tenantId, UUID accountId, UUID partyId, String code, String loginPhone);

    /** Why a code couldn't be sent now, or empty when it could. Asking never counts as a send. */
    Optional<Answer> refusal(UUID tenantId, UUID accountId, UUID partyId, String loginPhone);
}
