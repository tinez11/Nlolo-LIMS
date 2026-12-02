package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * "Change your password", opened from the console (2026-12-01, ticket 07; Authentik's lifeplatform-change-password flow
 * before). The person types their current password and a new one twice, under the same rules as every new password.
 * Then: the "password changed" text, every OTHER device signed out (their refresh tokens and sign-in sessions end; this
 * browser keeps its sign-in, so the console here carries on after a moment's silent renewal), and back to the page they
 * came from -- a page path on the console's own address, nothing else, as before.
 *
 * <p>Someone not signed in here (their sign-in session ended) signs in first and comes back.
 */
@Controller
class ChangePasswordPage {

    static final String PATH = SignInPage.PATH + "/change-password";

    private final LoginAccounts accounts;
    private final Passwords passwords;
    private final LoginAdministrationService administration;
    private final SignInEvents events;
    private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();
    private final HttpSessionRequestCache requests = new HttpSessionRequestCache();

    ChangePasswordPage(LoginAccounts accounts, Passwords passwords, LoginAdministrationService administration,
                       SignInEvents events) {
        this.events = events;
        this.accounts = accounts;
        this.passwords = passwords;
        this.administration = administration;
    }

    @GetMapping(PATH)
    String show(@RequestParam(name = "return_to", required = false) String returnTo, HttpServletRequest request,
                HttpServletResponse response, Model model) {
        if (signedIn(request) == null) {
            requests.saveRequest(request, response);
            return "redirect:" + SignInPage.PATH;
        }
        return page(model, safe(returnTo), List.of(), false, false);
    }

    @PostMapping(PATH)
    String change(@RequestParam String current, @RequestParam String password, @RequestParam String confirm,
                  @RequestParam(name = "return_to", required = false) String returnTo, HttpServletRequest request,
                  Model model) {
        String back = safe(returnTo);
        LoginAccounts.LoginAccount account = signedIn(request);
        if (account == null) return "redirect:" + SignInPage.PATH;
        // A wrong current password counts toward the same lockout as the sign-in page, and a locked login's current
        // password is not checked: an unattended signed-in browser is no place to guess passwords.
        // A try while locked is recorded as the sign-in page records one -- refused, never counted -- so it doesn't keep
        // the lock going (security audit 2026-12-02).
        boolean locked = events.isLocked(account.username());
        boolean wrongCurrent = locked || !passwords.matchesCurrent(current, account.passwordHash());
        if (wrongCurrent) {
            events.record(account.username(), account.accountId(),
                locked ? SignInEvents.Kind.REFUSED_LOCKED : SignInEvents.Kind.FAILED, request.getRemoteAddr());
        }
        List<Passwords.Broken> broken = wrongCurrent ? List.of()
            : passwords.check(account.accountId(), account.username(), password);
        boolean mismatch = !password.equals(confirm);
        if (wrongCurrent || !broken.isEmpty() || mismatch) return page(model, back, broken, mismatch, wrongCurrent);
        passwords.setOwn(account, password);
        administration.endAllBut(account.username(), request.getSession().getId());
        return "redirect:" + back;
    }

    /** The login signed in on this browser, if any and still open. */
    private LoginAccounts.LoginAccount signedIn(HttpServletRequest request) {
        SecurityContext context = contexts.loadDeferredContext(request).get();
        Authentication authentication = context == null ? null : context.getAuthentication();
        if (authentication == null || !authentication.isAuthenticated()) return null;
        return accounts.findByUsername(authentication.getName()).filter(LoginAccounts.LoginAccount::active).orElse(null);
    }

    /**
     * Only a page path on this address: "/staff/dashboard", never "//elsewhere" or "https://...". No control character
     * or backslash anywhere: browsers drop tabs and newlines from an address and read "\" as "/", so "/\t/evil.example"
     * would become "//evil.example" (security audit 2026-12-02).
     */
    static String safe(String returnTo) {
        if (returnTo == null || returnTo.length() > 2000 || !returnTo.startsWith("/") || returnTo.startsWith("//")
                || returnTo.chars().anyMatch(c -> c < 0x20 || c == 0x7f || c == '\\')) {
            return "/";
        }
        return returnTo;
    }

    private static String page(Model model, String back, List<Passwords.Broken> broken, boolean mismatch,
                               boolean wrongCurrent) {
        model.addAttribute("returnTo", back);
        model.addAttribute("broken", broken);
        model.addAttribute("mismatch", mismatch);
        model.addAttribute("wrongCurrent", wrongCurrent);
        return "login/change-password";
    }
}
