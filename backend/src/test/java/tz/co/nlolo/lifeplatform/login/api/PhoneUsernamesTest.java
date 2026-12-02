package tz.co.nlolo.lifeplatform.login.api;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** A phone login typed any way a person writes the number, stored one way, shown the way people know it. */
class PhoneUsernamesTest {

    @Test
    void everyEverydayFormOfANumberIsTheSameLogin() {
        for (String typed : new String[] {"0625573377", "0625 573 377", "0625-573-377", "625573377", "255625573377",
                "+255625573377", "+255 625 573 377", "00255625573377", "  0625573377  "}) {
            assertThat(PhoneUsernames.canonical(typed)).as(typed).isEqualTo("+255625573377");
        }
    }

    @Test
    void anythingElseIsAUsernameAsItStands() {
        assertThat(PhoneUsernames.canonical("staff.admin")).isEqualTo("staff.admin");
        assertThat(PhoneUsernames.canonical(" agent.senior@example.tz ")).isEqualTo("agent.senior@example.tz");
        // Not a Tanzanian number: too short, too long, or a national part starting 0.
        assertThat(PhoneUsernames.canonical("06255733")).isEqualTo("06255733");
        assertThat(PhoneUsernames.canonical("06255733771")).isEqualTo("06255733771");
        assertThat(PhoneUsernames.canonical("+2550625573377")).isEqualTo("+2550625573377");
        assertThat(PhoneUsernames.canonical(null)).isNull();
    }

    @Test
    void aPhoneLoginIsShownTheLocalWay() {
        assertThat(PhoneUsernames.forPeople("+255625573377")).isEqualTo("0625573377");
        assertThat(PhoneUsernames.forPeople("staff.admin")).isEqualTo("staff.admin");
        assertThat(PhoneUsernames.forPeople("amina@example.tz")).isEqualTo("amina@example.tz");
    }
}
