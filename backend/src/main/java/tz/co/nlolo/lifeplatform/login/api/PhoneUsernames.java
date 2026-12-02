package tz.co.nlolo.lifeplatform.login.api;

import java.util.regex.Pattern;

/**
 * Logins named by a phone number (2026-12-02, the user: "+255625573377 is too hard for normal users, they prefer
 * 0625573377"). Such a login is STORED one way, {@code +255625573377}, and TYPED any way a person writes a Tanzanian
 * number: {@code 0625573377}, {@code 0625 573 377}, {@code 625573377}, {@code 255625573377}, {@code +255...}. Every
 * lookup of a typed username goes through {@link #canonical}, so all of these find the same login -- and count toward
 * the same lockout. People are shown {@link #forPeople}, the {@code 0...} form they know.
 *
 * <p>The same accepted forms as {@code party.api.PhoneNumbers}, which the sign-in cannot use: the login module depends
 * on no other module. Unlike that one this never refuses: anything that is not a phone number -- {@code staff.admin},
 * an email address -- is a username as it stands.
 */
public final class PhoneUsernames {

    /** Spaces, dashes, dots and brackets people put in a number to read it. */
    private static final Pattern SEPARATORS = Pattern.compile("[\\s\\-.()]");
    private static final Pattern NATIONAL = Pattern.compile("[1-9]\\d{8}");
    private static final Pattern STORED = Pattern.compile("^\\+255(\\d{9})$");

    private PhoneUsernames() {}

    /** The stored form of a typed username: {@code +255XXXXXXXXX} for a phone number, else the username trimmed. */
    public static String canonical(String typed) {
        if (typed == null) return null;
        String trimmed = typed.strip();
        String digits = SEPARATORS.matcher(trimmed).replaceAll("");
        String national;
        if (digits.startsWith("+255")) national = digits.substring(4);
        else if (digits.startsWith("00255")) national = digits.substring(5);
        else if (digits.startsWith("255")) national = digits.substring(3);
        else if (digits.startsWith("0")) national = digits.substring(1);
        else national = digits;
        return NATIONAL.matcher(national).matches() ? "+255" + national : trimmed;
    }

    /** How a username is shown to a person: {@code 0625573377} for a phone login, any other username as it is. */
    public static String forPeople(String username) {
        if (username == null) return null;
        var stored = STORED.matcher(username);
        return stored.matches() ? "0" + stored.group(1) : username;
    }
}
