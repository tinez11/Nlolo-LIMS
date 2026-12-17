package tz.co.nlolo.lifeplatform.omnichannel.infrastructure;

import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * The caller's own party, from the token's party_id claim -- what registering a client records as its agent
 * (PartyController), and so the commission basis an education plan is quoted on. Null when the token names none or
 * names it unreadably, as registration treats it.
 */
final class AgentParty {

    private AgentParty() {}

    static UUID of(Jwt jwt) {
        String claim = jwt.getClaimAsString("party_id");
        if (claim == null || claim.isBlank()) return null;
        try {
            return UUID.fromString(claim);
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }
}
