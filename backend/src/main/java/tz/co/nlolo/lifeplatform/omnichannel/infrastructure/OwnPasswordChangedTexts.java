package tz.co.nlolo.lifeplatform.omnichannel.infrastructure;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tz.co.nlolo.lifeplatform.TenantContext;
import tz.co.nlolo.lifeplatform.login.api.PasswordChangedTexts;
import tz.co.nlolo.lifeplatform.omnichannel.application.PasswordChangedNotices;

import java.time.Instant;
import java.util.UUID;

/**
 * Our own sign-in's "password changed" texts (2026-12-01, ticket 07) go out through the same PasswordChangedNotices as
 * Authentik's webhook did: who gets it, the wording, the language and the support number are unchanged. Each change is
 * its own event, so it texts exactly once.
 */
@Component
class OwnPasswordChangedTexts implements PasswordChangedTexts {

    private static final Logger log = LoggerFactory.getLogger(OwnPasswordChangedTexts.class);

    private final PasswordChangedNotices notices;

    OwnPasswordChangedTexts(PasswordChangedNotices notices) {
        this.notices = notices;
    }

    @Override
    public void passwordChanged(UUID tenantId, UUID loginId, UUID partyId) {
        UUID before = TenantContext.getOrNull();
        TenantContext.set(tenantId);
        try {
            notices.passwordChanged(UUID.randomUUID().toString(), loginId, partyId, Instant.now());
        } catch (RuntimeException e) {
            // A notice that can't go never stops the password change itself.
            log.warn("Password-changed notice for login {} not texted: {}", loginId, e.toString());
        } finally {
            if (before != null) TenantContext.set(before); else TenantContext.clear();
        }
    }
}
