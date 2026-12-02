package tz.co.nlolo.lifeplatform.login.api;

import java.util.Optional;
import java.util.UUID;

/**
 * Texting a staff member their sign-in code (2026-12-01, ticket 06). The sign-in makes the code and checks it; whoever
 * implements this -- the messaging module, which holds the staff record's phone and language, the editable wording and
 * the caps (5 an hour, 1 a minute) -- only sends it. Declared here so the login module depends on nothing.
 */
public interface SignInCodeTexts {

    /** Texted; no phone to text; too many codes lately; or the gateway didn't take it. */
    enum Answer { SENT, NO_PHONE, TOO_MANY, NOT_SENT }

    /** What happened, and the last two digits of the number texted (shown on the page) when it was sent. */
    record Sent(Answer answer, String phoneEnding) {}

    /** Texts {@code code} to the staff member's phone; {@code loginPhone} is used only when the staff record has none. */
    Sent send(UUID tenantId, UUID staffId, String code, String loginPhone);

    /** Why a code couldn't be sent now, or empty when it could. Asking never counts as a send. */
    Optional<Answer> refusal(UUID tenantId, UUID staffId, String loginPhone);
}
