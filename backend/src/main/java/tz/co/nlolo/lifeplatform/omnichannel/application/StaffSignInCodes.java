package tz.co.nlolo.lifeplatform.omnichannel.application;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tz.co.nlolo.lifeplatform.communication.api.NotificationApi;
import tz.co.nlolo.lifeplatform.iam.api.StaffContacts;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyDetailView;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A staff member's sign-in code, texted (2026-11-14, spec 2026-11-14-staff-sign-in-code-design.md). The sign-in makes the
 * code and asks for it after the password (the login module's SignInSteps since 2026-12-01; Authentik from
 * 2026-11-19); the platform holds the phone and language, the wording -- the editable STAFF_SIGN_IN_CODE template --
 * and the caps. The code is never logged and never kept: {@code sendSystemSms} records no message-log row.
 *
 * <p>Agents and customers too since 2026-12-02 (the user: "do the sms otp for customers and agents"). Where a code
 * goes, first found first: the staff record's phone (in its language); the client record's ({@code partyId}, an
 * agent's or customer's, Swahili unless it says English); the phone on the login itself. The class keeps its name: the
 * template is still STAFF_SIGN_IN_CODE, its words fit anyone.
 *
 * <p>Whether to ask for a code at all is the sign-in's, under the STAFF_SIGN_IN_CODE switch; production refuses to
 * start with it off (ProductionSettingsGuard).
 *
 * <p>The caps -- {@link #MAX_PER_HOUR} an hour and one a minute, per person -- are held in memory, as the public quote's
 * are (one backend in the pilot): a restart only forgets recent sends. They stop a stream of texts; the code page
 * itself spends a code after three wrong tries (SignInCodePage).
 */
@Service
public class StaffSignInCodes {

    /** What the sign-in is told: texted; no phone to text; too many codes lately; or the gateway did not take it. */
    public enum Result { SENT, NO_PHONE, TOO_MANY, NOT_SENT }

    static final String TEMPLATE = "STAFF_SIGN_IN_CODE";
    static final int MAX_PER_HOUR = 5;
    static final Duration MIN_GAP = Duration.ofMinutes(1);
    private static final Logger log = LoggerFactory.getLogger(StaffSignInCodes.class);

    private final StaffContacts staff;
    private final PartyApi parties;
    private final NotificationApi notifications;
    private final Clock clock;
    private final Map<UUID, Deque<Instant>> sends = new ConcurrentHashMap<>();

    @Autowired
    public StaffSignInCodes(StaffContacts staff, PartyApi parties, NotificationApi notifications) {
        this(staff, parties, notifications, Clock.systemUTC());
    }

    StaffSignInCodes(StaffContacts staff, PartyApi parties, NotificationApi notifications, Clock clock) {
        this.staff = staff;
        this.parties = parties;
        this.notifications = notifications;
        this.clock = clock;
    }

    /** Where a code goes and in which language. */
    private record Contact(String phone, String language) {}

    /**
     * The staff record's phone; else the client record's ({@code partyId}); else the login's. {@code loginPhone} is the
     * {@code phone} on the login itself, set when it was made (FIRST_ADMIN_PHONE, or deploy/server/add-user.sh
     * --phone): the first administrator has no staff record until their first sign-in, and without it nobody could sign
     * in to give anyone a phone. A login phone that is not a phone number is ignored.
     */
    private Contact contact(UUID userId, UUID partyId, String loginPhone) {
        Optional<String> staffPhone = staff.phoneOf(userId);
        if (staffPhone.isPresent()) return new Contact(staffPhone.get(), staff.languageOf(userId));
        if (partyId != null) {
            try {
                PartyDetailView party = parties.getPartyDetail(partyId);
                String phone = party.phoneNumber() == null || party.phoneNumber().isBlank() ? null : party.phoneNumber().trim();
                // Swahili unless their record says English, as their invite text is (2026-11-08).
                String language = "en".equalsIgnoreCase(party.preferredLanguage()) ? "en" : "sw";
                if (phone != null) return new Contact(phone, language);
                String fallback = asPhone(loginPhone);
                return fallback == null ? null : new Contact(fallback, language);
            } catch (RuntimeException e) {
                log.warn("Sign-in code: client record {} could not be read ({}); the login's phone is used", partyId,
                    e.getMessage());
            }
        }
        String fallback = asPhone(loginPhone);
        return fallback == null ? null : new Contact(fallback, staff.languageOf(userId));
    }

    /** In the tenant already set from the request: the person's own. */
    public Result send(UUID userId, UUID partyId, String code, String loginPhone) {
        Contact to = contact(userId, partyId, loginPhone);
        if (to == null) {
            log.info("Sign-in code for login {} not texted: no phone on the staff record, client record or login", userId);
            return Result.NO_PHONE;
        }
        String phone = to.phone();
        if (!withinCaps(userId, true)) {
            log.info("Sign-in code for staff user {} not texted: over the cap", userId);
            return Result.TOO_MANY;
        }
        // The wording in force, in their language -- unless an edit dropped the code, when the built-in text goes:
        // a sign-in code message without the code locks everyone out.
        String body = notifications.renderSystemTemplate(TEMPLATE, to.language(), Map.of("code", code))
            .filter(text -> text.contains(code))
            .orElseGet(() -> {
                log.warn("The {} wording in force does not carry the code; the built-in text was sent", TEMPLATE);
                return builtIn(code);
            });
        String failure = notifications.sendSystemSms(phone, TEMPLATE, body);
        if (failure != null) {
            log.warn("Sign-in code for staff user {} not texted: {}", userId, failure);
            return Result.NOT_SENT;
        }
        return Result.SENT;
    }

    /**
     * Why a code could not be sent now -- no phone, or over a cap -- or empty when it could. Asked before the code step
     * (2026-11-19), so the code page can say why no code came; asking never counts as a send.
     */
    public Optional<Result> refusal(UUID userId, UUID partyId, String loginPhone) {
        if (contact(userId, partyId, loginPhone) == null) return Optional.of(Result.NO_PHONE);
        if (!withinCaps(userId, false)) return Optional.of(Result.TOO_MANY);
        return Optional.empty();
    }

    /** The phone a code goes to: the staff record's, else the login's when it is a phone number. */
    public Optional<String> phoneFor(UUID userId, UUID partyId, String loginPhone) {
        return Optional.ofNullable(contact(userId, partyId, loginPhone)).map(Contact::phone);
    }

    static String builtIn(String code) {
        return "Your Nlolo sign-in code is " + code + ". It expires in 5 minutes. Never share it.";
    }

    private static String asPhone(String value) {
        if (value == null) return null;
        String trimmed = value.trim();
        return trimmed.matches("\\+?\\d{9,15}") ? trimmed : null;
    }

    /**
     * One a minute and {@link #MAX_PER_HOUR} an hour. With {@code count}, a send let through is counted, whatever the
     * gateway then says; without, it is only a question.
     */
    private boolean withinCaps(UUID userId, boolean count) {
        Instant now = clock.instant();
        Deque<Instant> recent = sends.computeIfAbsent(userId, k -> new ArrayDeque<>());
        synchronized (recent) {
            while (!recent.isEmpty() && !recent.peekFirst().isAfter(now.minus(Duration.ofHours(1)))) recent.pollFirst();
            if (recent.size() >= MAX_PER_HOUR) return false;
            if (!recent.isEmpty() && recent.peekLast().isAfter(now.minus(MIN_GAP))) return false;
            if (count) recent.addLast(now);
            return true;
        }
    }
}
