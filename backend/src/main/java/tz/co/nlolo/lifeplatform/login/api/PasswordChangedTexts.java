package tz.co.nlolo.lifeplatform.login.api;

import java.util.UUID;

/**
 * "Your password was changed -- if this wasn't you, call us" (2026-11-06; in process since 2026-12-01, ticket 07).
 * The sign-in says when a person set their OWN password -- on Change password, after a temporary one, or by a reset --
 * never when an administrator issued one. The messaging module texts it, to the client or staff record's phone in that
 * record's language, on a background thread; it never throws.
 */
public interface PasswordChangedTexts {

    /** {@code partyId} for agents and customers; null for staff, who are found by {@code loginId}. */
    void passwordChanged(UUID tenantId, UUID loginId, UUID partyId);
}
