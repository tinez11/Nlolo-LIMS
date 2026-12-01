package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.io.IOException;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * "Choose your own password" (2026-12-01): after a temporary password, the person chooses their own before they are
 * signed in. Until they have, they are NOT signed in -- the sign-in succeeded, but the session holds only a pending
 * change, never a signed-in context -- so the temporary password alone can never reach the console.
 */
@Controller
class NewPasswordPage {

    static final String PATH = SignInPage.PATH + "/new-password";
    static final String PENDING = NewPasswordPage.class.getName() + ".PENDING";
    /** How long the page stays open after the temporary password was accepted. */
    static final Duration OPEN_FOR = Duration.ofMinutes(10);

    /** Who is choosing, and since when. In the session only. */
    record Pending(UUID accountId, String username, Instant since) implements Serializable {}

    private final LoginAccounts accounts;
    private final Passwords passwords;
    private final SessionRegistry sessions;
    private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();
    private final HttpSessionRequestCache requests = new HttpSessionRequestCache();

    NewPasswordPage(LoginAccounts accounts, Passwords passwords, SessionRegistry sessions) {
        this.accounts = accounts;
        this.passwords = passwords;
        this.sessions = sessions;
    }

    @GetMapping(PATH)
    String show(HttpSession session, Model model) {
        if (pending(session) == null) return "redirect:" + SignInPage.PATH;
        model.addAttribute("broken", List.of());
        model.addAttribute("username", pending(session).username());
        model.addAttribute("mismatch", false);
        return "login/new-password";
    }

    @PostMapping(PATH)
    String choose(@RequestParam String password, @RequestParam String confirm, HttpServletRequest request,
                  HttpServletResponse response, Model model) throws IOException {
        HttpSession session = request.getSession();
        Pending pending = pending(session);
        if (pending == null) return "redirect:" + SignInPage.PATH;
        List<Passwords.Broken> broken = passwords.check(pending.accountId(), pending.username(), password);
        boolean mismatch = !password.equals(confirm);
        if (!broken.isEmpty() || mismatch) {
            model.addAttribute("broken", broken);
            model.addAttribute("mismatch", mismatch);
            model.addAttribute("username", pending.username());
            return "login/new-password";
        }
        passwords.set(pending.accountId(), password, false);
        session.removeAttribute(PENDING);
        signIn(pending.username(), request, response);
        SavedRequest saved = requests.getRequest(request, response);
        return "redirect:" + (saved != null ? saved.getRedirectUrl() : "/");
    }

    /** Now they are signed in: a fresh session id, the signed-in context, and the session registered for closing. */
    private void signIn(String username, HttpServletRequest request, HttpServletResponse response) {
        LoginAccounts.LoginAccount account = accounts.findByUsername(username).orElseThrow();
        User principal = (User) User.withUsername(account.username()).password(account.passwordHash())
            .authorities("ROLE_LOGIN").build();
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(
            principal, null, principal.getAuthorities());
        request.changeSessionId();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        sessions.registerNewSession(request.getSession().getId(), principal);
    }

    private static Pending pending(HttpSession session) {
        if (!(session.getAttribute(PENDING) instanceof Pending p)) return null;
        if (p.since().plus(OPEN_FOR).isBefore(Instant.now())) {
            session.removeAttribute(PENDING);
            return null;
        }
        return p;
    }

    /**
     * After the password is accepted: a login that must choose its own password is NOT left signed in -- the signed-in
     * context Spring just stored is replaced by an empty one, and the person goes to choose. Everyone else carries on
     * to where they were going.
     */
    static final class SuccessHandler implements AuthenticationSuccessHandler {

        private final LoginAccounts accounts;
        private final AuthenticationSuccessHandler carryOn = new SavedRequestAwareAuthenticationSuccessHandler();
        private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();

        SuccessHandler(LoginAccounts accounts) {
            this.accounts = accounts;
        }

        @Override
        public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                            Authentication authentication) throws IOException, jakarta.servlet.ServletException {
            LoginAccounts.LoginAccount account = accounts.findByUsername(authentication.getName()).orElse(null);
            if (account == null || !account.mustChangePassword()) {
                carryOn.onAuthenticationSuccess(request, response, authentication);
                return;
            }
            SecurityContext empty = SecurityContextHolder.createEmptyContext();
            SecurityContextHolder.setContext(empty);
            contexts.saveContext(empty, request, response);
            request.getSession().setAttribute(PENDING, new Pending(account.accountId(), account.username(), Instant.now()));
            response.sendRedirect(request.getContextPath() + PATH);
        }
    }
}
