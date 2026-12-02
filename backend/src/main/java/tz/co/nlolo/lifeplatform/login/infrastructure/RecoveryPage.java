package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Choosing a new password after "Forgot your password?" (2026-12-01, ticket 08). The /reset page texts a code to the
 * phone on the client record; the right code gives the browser a one-time link here. Opening it uses it up and lets the
 * person choose a new password for {@link #OPEN_FOR}, under the usual rules. Then:
 * <ul>
 *   <li>the reset is recorded, which ends any lockout (the user's decision: whoever proved they hold the phone and set
 *   a new password shouldn't wait out a lock);</li>
 *   <li>they are texted that their password changed;</li>
 *   <li>every device is signed out (whoever had the old password is out too);</li>
 *   <li>"Password saved", and they log in with the new one.</li>
 * </ul>
 * A used or expired link says so and offers a new code.
 */
@Controller
class RecoveryPage {

    static final String PATH = SignInPage.PATH + "/reset";
    static final String CHOOSE = PATH + "/new-password";
    static final String PENDING = RecoveryPage.class.getName() + ".PENDING";
    static final Duration OPEN_FOR = Duration.ofMinutes(10);

    record Pending(UUID accountId, Instant since) implements Serializable {}

    private final RecoveryLinks links;
    private final LoginAccounts accounts;
    private final Passwords passwords;
    private final SignInEvents events;
    private final LoginAdministrationService administration;

    RecoveryPage(RecoveryLinks links, LoginAccounts accounts, Passwords passwords, SignInEvents events,
                 LoginAdministrationService administration) {
        this.links = links;
        this.accounts = accounts;
        this.passwords = passwords;
        this.events = events;
        this.administration = administration;
    }

    @GetMapping(PATH + "/{token}")
    String open(@PathVariable String token, HttpServletRequest request, Model model) {
        var accountId = links.use(token);
        if (accountId.isEmpty()) return notice(model, "expired");
        request.getSession().setAttribute(PENDING, new Pending(accountId.get(), Instant.now()));
        // Off the link's address at once, so a reload or the browser's history can't show it again.
        return "redirect:" + CHOOSE;
    }

    @GetMapping(CHOOSE)
    String show(HttpServletRequest request, Model model) {
        LoginAccounts.LoginAccount account = pendingAccount(request.getSession());
        if (account == null) return notice(model, "expired");
        return page(model, account, List.of(), false);
    }

    @PostMapping(CHOOSE)
    String choose(@RequestParam String password, @RequestParam String confirm, HttpServletRequest request, Model model) {
        HttpSession session = request.getSession();
        LoginAccounts.LoginAccount account = pendingAccount(session);
        if (account == null) return notice(model, "expired");
        List<Passwords.Broken> broken = passwords.check(account.accountId(), account.username(), password);
        boolean mismatch = !password.equals(confirm);
        if (!broken.isEmpty() || mismatch) return page(model, account, broken, mismatch);
        passwords.setOwn(account, password);
        events.record(account.username(), account.accountId(), SignInEvents.Kind.PASSWORD_RESET, request.getRemoteAddr());
        administration.endEverything(account.username());
        session.removeAttribute(PENDING);
        return notice(model, "saved");
    }

    private LoginAccounts.LoginAccount pendingAccount(HttpSession session) {
        if (!(session.getAttribute(PENDING) instanceof Pending p)) return null;
        if (p.since().plus(OPEN_FOR).isBefore(Instant.now())) {
            session.removeAttribute(PENDING);
            return null;
        }
        // A login closed, or moved to staff, since the code was checked can't be reset now.
        return accounts.findById(p.accountId()).filter(LoginAccounts.LoginAccount::active)
            .filter(a -> !a.workspaces().contains("staff")).orElse(null);
    }

    private static String page(Model model, LoginAccounts.LoginAccount account, List<Passwords.Broken> broken,
                               boolean mismatch) {
        model.addAttribute("mode", "reset");
        model.addAttribute("action", CHOOSE);
        model.addAttribute("username", account.username());
        model.addAttribute("broken", broken);
        model.addAttribute("mismatch", mismatch);
        return "login/new-password";
    }

    private static String notice(Model model, String which) {
        model.addAttribute("which", which);
        return "login/notice";
    }
}
