package tz.co.nlolo.lifeplatform.omnichannel.application;

import org.junit.jupiter.api.Test;
import tz.co.nlolo.lifeplatform.communication.api.NotificationApi;
import tz.co.nlolo.lifeplatform.iam.api.StaffContacts;
import tz.co.nlolo.lifeplatform.party.api.PartyApi;
import tz.co.nlolo.lifeplatform.party.api.PartyDetailView;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * A staff member's sign-in code (2026-11-14; Authentik cut-over ticket 05, 2026-11-19): no phone, the editable wording,
 * its fallback, a refusal, and the caps that moved here from Keycloak. Whether to ask for a code at all is the
 * sign-in's (SignInSteps), so there is no "off" answer.
 */
class StaffSignInCodesTest {

    private final StaffContacts staff = mock(StaffContacts.class);
    private final NotificationApi notifications = mock(NotificationApi.class);
    private final PartyApi parties = mock(PartyApi.class);
    private final UUID user = UUID.randomUUID();
    private static final String PHONE = "+255755418369";
    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-19T08:00:00Z"));

    private StaffSignInCodes codes() {
        return new StaffSignInCodes(staff, parties, notifications, clock);
    }

    private void aStaffMemberWithAPhone() {
        when(staff.phoneOf(user)).thenReturn(Optional.of(PHONE));
        when(staff.languageOf(user)).thenReturn("en");
        when(notifications.renderSystemTemplate(any(), any(), any())).thenAnswer(i ->
            Optional.of("Your Nlolo sign-in code is " + ((Map<?, ?>) i.getArgument(2)).get("code") + "."));
    }

    @Test
    void noPhoneIsSaidAndNothingIsSent() {
        when(staff.phoneOf(user)).thenReturn(Optional.empty());
        assertThat(codes().send(user, null, "123456", null)).isEqualTo(StaffSignInCodes.Result.NO_PHONE);
        verify(notifications, never()).sendSystemSms(anyString(), anyString(), anyString());
    }

    /** The first administrator, made on the server with --phone, has no staff record until they first sign in. */
    @Test
    void withNoStaffRecordPhoneTheLoginsOwnPhoneIsUsedAndTheRecordWinsWhenThereIsOne() {
        when(staff.phoneOf(user)).thenReturn(Optional.empty());
        when(staff.languageOf(user)).thenReturn("en");
        when(notifications.renderSystemTemplate(any(), any(), any()))
            .thenReturn(Optional.of("Your Nlolo sign-in code is 123456."));
        assertThat(codes().send(user, null, "123456", " +255700000002 ")).isEqualTo(StaffSignInCodes.Result.SENT);
        verify(notifications).sendSystemSms("+255700000002", "STAFF_SIGN_IN_CODE", "Your Nlolo sign-in code is 123456.");

        when(staff.phoneOf(user)).thenReturn(Optional.of(PHONE));
        clock.advance(Duration.ofMinutes(2));
        assertThat(codes().send(user, null, "123456", "+255700000002")).isEqualTo(StaffSignInCodes.Result.SENT);
        verify(notifications).sendSystemSms(PHONE, "STAFF_SIGN_IN_CODE", "Your Nlolo sign-in code is 123456.");
    }

    /** The login's phone is only trusted when it is one: a username or other key must never be texted. */
    @Test
    void aLoginPhoneThatIsNotAPhoneNumberIsNoPhone() {
        when(staff.phoneOf(user)).thenReturn(Optional.empty());
        assertThat(codes().send(user, null, "123456", "staff.underwriter")).isEqualTo(StaffSignInCodes.Result.NO_PHONE);
        assertThat(codes().send(user, null, "123456", "   ")).isEqualTo(StaffSignInCodes.Result.NO_PHONE);
        verify(notifications, never()).sendSystemSms(anyString(), anyString(), anyString());
    }

    @Test
    void theWordingInTheirLanguageCarriesTheCode() {
        when(staff.phoneOf(user)).thenReturn(Optional.of(PHONE));
        when(staff.languageOf(user)).thenReturn("sw");
        when(notifications.renderSystemTemplate("STAFF_SIGN_IN_CODE", "sw", Map.of("code", "123456")))
            .thenReturn(Optional.of("Namba yako ya kuingia Nlolo ni 123456."));

        assertThat(codes().send(user, null, "123456", null)).isEqualTo(StaffSignInCodes.Result.SENT);
        verify(notifications).sendSystemSms(PHONE, "STAFF_SIGN_IN_CODE", "Namba yako ya kuingia Nlolo ni 123456.");
    }

    @Test
    void aWordingThatLostTheCodeFallsBackToTheBuiltInText() {
        when(staff.phoneOf(user)).thenReturn(Optional.of(PHONE));
        when(staff.languageOf(user)).thenReturn("en");
        when(notifications.renderSystemTemplate(any(), any(), any())).thenReturn(Optional.of("Your code is on its way."));

        assertThat(codes().send(user, null, "654321", null)).isEqualTo(StaffSignInCodes.Result.SENT);
        verify(notifications).sendSystemSms(PHONE, "STAFF_SIGN_IN_CODE",
            "Your Nlolo sign-in code is 654321. It expires in 5 minutes. Never share it.");
    }

    /** 2026-12-02: an agent's or customer's code goes to the phone on their client record, Swahili unless it says English. */
    @Test
    void anAgentOrCustomerIsTextedAtTheirClientRecordInTheirLanguage() {
        UUID party = UUID.randomUUID();
        when(staff.phoneOf(user)).thenReturn(Optional.empty());
        PartyDetailView client = org.mockito.Mockito.mock(PartyDetailView.class);
        when(client.phoneNumber()).thenReturn("+255625573377");
        when(client.preferredLanguage()).thenReturn(null);
        when(parties.getPartyDetail(party)).thenReturn(client);
        when(notifications.renderSystemTemplate("STAFF_SIGN_IN_CODE", "sw", Map.of("code", "123456")))
            .thenReturn(Optional.of("Namba yako ya kuingia Nlolo ni 123456."));

        assertThat(codes().send(user, party, "123456", "+255700000002")).isEqualTo(StaffSignInCodes.Result.SENT);
        // The client record's phone, not the login's; Swahili, since the record names no language.
        verify(notifications).sendSystemSms("+255625573377", "STAFF_SIGN_IN_CODE", "Namba yako ya kuingia Nlolo ni 123456.");
        assertThat(codes().phoneFor(user, party, "+255700000002")).contains("+255625573377");
    }

    @Test
    void aClientRecordInEnglishGetsTheEnglishWording() {
        UUID party = UUID.randomUUID();
        when(staff.phoneOf(user)).thenReturn(Optional.empty());
        PartyDetailView client = org.mockito.Mockito.mock(PartyDetailView.class);
        when(client.phoneNumber()).thenReturn("+255625573377");
        when(client.preferredLanguage()).thenReturn("en");
        when(parties.getPartyDetail(party)).thenReturn(client);
        when(notifications.renderSystemTemplate("STAFF_SIGN_IN_CODE", "en", Map.of("code", "123456")))
            .thenReturn(Optional.of("Your Nlolo sign-in code is 123456."));

        assertThat(codes().send(user, party, "123456", null)).isEqualTo(StaffSignInCodes.Result.SENT);
        verify(notifications).sendSystemSms("+255625573377", "STAFF_SIGN_IN_CODE", "Your Nlolo sign-in code is 123456.");
    }

    /** A client record with no phone: the login's own phone, else nobody to text. */
    @Test
    void aClientRecordWithNoPhoneFallsBackToTheLoginsPhone() {
        UUID party = UUID.randomUUID();
        when(staff.phoneOf(user)).thenReturn(Optional.empty());
        PartyDetailView client = org.mockito.Mockito.mock(PartyDetailView.class);
        when(client.phoneNumber()).thenReturn(null);
        when(parties.getPartyDetail(party)).thenReturn(client);
        when(notifications.renderSystemTemplate(any(), any(), any())).thenReturn(Optional.of("code 123456"));

        assertThat(codes().refusal(user, party, null)).contains(StaffSignInCodes.Result.NO_PHONE);
        assertThat(codes().send(user, party, "123456", "+255700000002")).isEqualTo(StaffSignInCodes.Result.SENT);
        verify(notifications).sendSystemSms("+255700000002", "STAFF_SIGN_IN_CODE", "code 123456");
    }

    @Test
    void aGatewayRefusalIsNotSent() {
        aStaffMemberWithAPhone();
        when(notifications.sendSystemSms(any(), any(), any())).thenReturn("Recipient is not on the SMS testing allowlist");

        assertThat(codes().send(user, null, "123456", null)).isEqualTo(StaffSignInCodes.Result.NOT_SENT);
    }

    @Test
    void oneCodeAMinute() {
        aStaffMemberWithAPhone();
        StaffSignInCodes codes = codes();

        assertThat(codes.send(user, null, "111111", null)).isEqualTo(StaffSignInCodes.Result.SENT);
        clock.advance(Duration.ofSeconds(30));
        assertThat(codes.send(user, null, "222222", null)).isEqualTo(StaffSignInCodes.Result.TOO_MANY);
        clock.advance(Duration.ofSeconds(31));
        assertThat(codes.send(user, null, "333333", null)).isEqualTo(StaffSignInCodes.Result.SENT);
        verify(notifications, times(2)).sendSystemSms(anyString(), anyString(), anyString());
    }

    @Test
    void fiveCodesAnHourThenNoneUntilTheOldestIsAnHourOld() {
        aStaffMemberWithAPhone();
        StaffSignInCodes codes = codes();

        for (int i = 0; i < 5; i++) {
            assertThat(codes.send(user, null, "10000" + i, null)).as("code %d", i + 1).isEqualTo(StaffSignInCodes.Result.SENT);
            clock.advance(Duration.ofMinutes(2));
        }
        assertThat(codes.send(user, null, "100005", null)).isEqualTo(StaffSignInCodes.Result.TOO_MANY);
        clock.advance(Duration.ofMinutes(51)); // the first code is now an hour old
        assertThat(codes.send(user, null, "100006", null)).isEqualTo(StaffSignInCodes.Result.SENT);
    }

    /**
     * Asked before the code step (2026-11-19, the user's choice), so the code page can show the reason (Authentik's pages
     * showed no refused send). Asking never counts as a send.
     */
    @Test
    void askingWhetherACodeCanBeSentSaysWhyNotAndSpendsNothing() {
        when(staff.phoneOf(user)).thenReturn(Optional.empty());
        StaffSignInCodes codes = codes();
        assertThat(codes.refusal(user, null, null)).contains(StaffSignInCodes.Result.NO_PHONE);
        assertThat(codes.refusal(user, null, "+255700000002")).isEmpty();

        aStaffMemberWithAPhone();
        assertThat(codes.refusal(user, null, null)).isEmpty();
        assertThat(codes.refusal(user, null, null)).isEmpty(); // asking twice is not two sends
        assertThat(codes.send(user, null, "111111", null)).isEqualTo(StaffSignInCodes.Result.SENT);
        assertThat(codes.refusal(user, null, null)).contains(StaffSignInCodes.Result.TOO_MANY);
        clock.advance(Duration.ofSeconds(61));
        assertThat(codes.refusal(user, null, null)).isEmpty();
        verify(notifications, times(1)).sendSystemSms(anyString(), anyString(), anyString());
    }

    @Test
    void theCapsArePerPerson() {
        aStaffMemberWithAPhone();
        UUID other = UUID.randomUUID();
        when(staff.phoneOf(other)).thenReturn(Optional.of("+255700000003"));
        when(staff.languageOf(other)).thenReturn("en");
        StaffSignInCodes codes = codes();

        assertThat(codes.send(user, null, "111111", null)).isEqualTo(StaffSignInCodes.Result.SENT);
        assertThat(codes.send(other, null, "222222", null)).isEqualTo(StaffSignInCodes.Result.SENT);
    }

    static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
