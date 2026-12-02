package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import tz.co.nlolo.lifeplatform.login.api.SignInCodeTexts;

import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;

/**
 * The sign-in code (2026-12-01, ticket 06; staff since 2026-11-14, agents and customers since 2026-12-02): after the
 * right password the person types the six-digit code texted to their phone -- a staff member's staff record, an agent's
 * or customer's client record. The code works for {@link #VALID_FOR}; three wrong
 * codes end the sign-in (Keycloak's rule, as the approved drafts show); "Send a new code" is held to the same caps as
 * every send (5 an hour, 1 a minute -- StaffSignInCodes). Only a hash of the code is kept, in the session.
 */
@Controller
class SignInCodePage {

    static final String PATH = SignInPage.PATH + "/code";
    static final String CODE = SignInCodePage.class.getName() + ".CODE";
    static final Duration VALID_FOR = Duration.ofMinutes(5);
    static final int WRONG_ALLOWED = 3;

    /** The code sent, as a hash, when, how many wrong tries so far, and the number's last two digits. */
    record Code(String hash, Instant sentAt, int wrong, String phoneEnding) implements Serializable {
        Code oneMoreWrong() {
            return new Code(hash, sentAt, wrong + 1, phoneEnding);
        }
    }

    private final SignInSteps steps;
    private final LoginAccounts accounts;
    private final SignInCodeTexts texts;
    private final SecureRandom random = new SecureRandom();

    SignInCodePage(SignInSteps steps, LoginAccounts accounts, SignInCodeTexts texts) {
        this.steps = steps;
        this.accounts = accounts;
        this.texts = texts;
    }

    @GetMapping(PATH)
    String show(HttpServletRequest request, Model model) {
        HttpSession session = request.getSession();
        SignInSteps.Pending pending = atThisStep(session);
        if (pending == null) return "redirect:" + SignInPage.PATH;
        if (session.getAttribute(CODE) instanceof Code code) return page(model, "default", code.phoneEnding());
        return send(pending, session, model);
    }

    @PostMapping(PATH)
    String check(@RequestParam String code, HttpServletRequest request, HttpServletResponse response, Model model) {
        HttpSession session = request.getSession();
        SignInSteps.Pending pending = atThisStep(session);
        if (pending == null) return "redirect:" + SignInPage.PATH;
        if (!(session.getAttribute(CODE) instanceof Code sent)) return send(pending, session, model);
        boolean fresh = sent.sentAt().plus(VALID_FOR).isAfter(Instant.now());
        if (fresh && MessageDigest.isEqual(hash(code.strip()).getBytes(StandardCharsets.US_ASCII),
                sent.hash().getBytes(StandardCharsets.US_ASCII))) {
            session.removeAttribute(CODE);
            return steps.advance(pending.withCodeDone(), request, response);
        }
        Code after = sent.oneMoreWrong();
        if (after.wrong() >= WRONG_ALLOWED) {
            session.removeAttribute(CODE);
            steps.abandon(session);
            return page(model, "ended", null);
        }
        session.setAttribute(CODE, after);
        return page(model, fresh ? "wrong" : "expired", sent.phoneEnding());
    }

    @PostMapping(PATH + "/new")
    String sendAgain(HttpServletRequest request, Model model) {
        HttpSession session = request.getSession();
        SignInSteps.Pending pending = atThisStep(session);
        if (pending == null) return "redirect:" + SignInPage.PATH;
        return send(pending, session, model);
    }

    /** A new code, within the caps; the earlier one stops working once a new one is sent. */
    private String send(SignInSteps.Pending pending, HttpSession session, Model model) {
        LoginAccounts.LoginAccount account = accounts.findById(pending.accountId()).orElseThrow();
        String code = String.format("%06d", random.nextInt(1_000_000));
        SignInCodeTexts.Sent sent = texts.send(account.tenantId(), account.accountId(), account.partyId(), code,
            account.phone());
        switch (sent.answer()) {
            case SENT -> {
                session.setAttribute(CODE, new Code(hash(code), Instant.now(), 0, sent.phoneEnding()));
                return page(model, "default", sent.phoneEnding());
            }
            case NO_PHONE -> {
                steps.abandon(session);
                return page(model, "no-phone", null);
            }
            case TOO_MANY -> {
                Code earlier = session.getAttribute(CODE) instanceof Code c ? c : null;
                return page(model, "too-many", earlier == null ? null : earlier.phoneEnding());
            }
            default -> {
                Code earlier = session.getAttribute(CODE) instanceof Code c ? c : null;
                return page(model, "not-sent", earlier == null ? null : earlier.phoneEnding());
            }
        }
    }

    /** Someone part-way through whose next step is this one. */
    private SignInSteps.Pending atThisStep(HttpSession session) {
        SignInSteps.Pending pending = steps.pending(session);
        return pending != null && PATH.equals(steps.nextStep(pending)) ? pending : null;
    }

    private static String page(Model model, String state, String phoneEnding) {
        model.addAttribute("state", state);
        model.addAttribute("phoneEnding", phoneEnding);
        return "login/code";
    }

    private static String hash(String code) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(code.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
