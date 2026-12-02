package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.savedrequest.HttpSessionRequestCache;
import org.springframework.security.web.savedrequest.SavedRequest;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * What happens after the right password (2026-12-01, tickets 03 and 06), in Authentik's order: the person types the
 * code texted to them; then anyone on a temporary password chooses their own; then -- only then -- they are signed
 * in. Until every step is done the session holds a {@link Pending}, never a signed-in context, so no step can be
 * skipped by going straight to the console.
 *
 * <p>The code is asked of EVERYONE -- staff, agents and customers (agents and customers since 2026-12-02, the user:
 * "do the sms otp for customers and agents") -- when {@code STAFF_SIGN_IN_CODE} is on (production refuses it off; the
 * setting keeps its name so no server's settings change), and always of the usernames in
 * {@code app.login.sign-in-code.always-for} -- the e2e tester, as Authentik's dev blueprint did.
 */
@Component
class SignInSteps implements AuthenticationSuccessHandler {

    static final String PENDING = SignInSteps.class.getName() + ".PENDING";
    /** How long the steps after the password stay open. */
    static final Duration OPEN_FOR = Duration.ofMinutes(10);

    /** Someone part-way through: who, since when, and whether their code is done. In the session only. */
    record Pending(UUID accountId, String username, Instant since, boolean codeDone) implements Serializable {
        Pending withCodeDone() {
            return new Pending(accountId, username, since, true);
        }
    }

    private final LoginAccounts accounts;
    private final SessionRegistry sessions;
    private final boolean codeOn;
    private final Set<String> codeAlwaysFor;
    private final AuthenticationSuccessHandler carryOn = new SavedRequestAwareAuthenticationSuccessHandler();
    private final HttpSessionSecurityContextRepository contexts = new HttpSessionSecurityContextRepository();
    private final HttpSessionRequestCache requests = new HttpSessionRequestCache();

    SignInSteps(LoginAccounts accounts, SessionRegistry sessions,
                @Value("${app.staff-sign-in-code.enabled:false}") boolean codeOn,
                @Value("${app.login.sign-in-code.always-for:}") String codeAlwaysFor) {
        this.accounts = accounts;
        this.sessions = sessions;
        this.codeOn = codeOn;
        this.codeAlwaysFor = Arrays.stream(codeAlwaysFor.split(",")).map(String::strip)
            .filter(s -> !s.isEmpty()).map(String::toLowerCase).collect(Collectors.toSet());
    }

    /** The password was right. Anyone with no step left carries on; anyone else is held at their next step. */
    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
                                        Authentication authentication) throws IOException, jakarta.servlet.ServletException {
        LoginAccounts.LoginAccount account = accounts.findByUsername(authentication.getName()).orElse(null);
        if (account == null || (!needsCode(account) && !account.mustChangePassword())) {
            SignInLimit.signedIn(request.getSession());
            carryOn.onAuthenticationSuccess(request, response, authentication);
            return;
        }
        SecurityContext empty = SecurityContextHolder.createEmptyContext();
        SecurityContextHolder.setContext(empty);
        contexts.saveContext(empty, request, response);
        Pending pending = new Pending(account.accountId(), account.username(), Instant.now(), false);
        request.getSession().setAttribute(PENDING, pending);
        response.sendRedirect(request.getContextPath() + nextStep(account, pending));
    }

    /** The page for the step {@code pending} is at, or null when every step is done. */
    String nextStep(Pending pending) {
        return accounts.findById(pending.accountId()).map(a -> nextStep(a, pending)).orElse(null);
    }

    /** The page for the step after {@code pending}, or null when every step is done. */
    String nextStep(LoginAccounts.LoginAccount account, Pending pending) {
        if (needsCode(account) && !pending.codeDone()) return SignInCodePage.PATH;
        if (account.mustChangePassword()) return NewPasswordPage.PATH;
        return null;
    }

    /** Someone part-way through, if the steps are still open. */
    Pending pending(HttpSession session) {
        if (!(session.getAttribute(PENDING) instanceof Pending p)) return null;
        if (p.since().plus(OPEN_FOR).isBefore(Instant.now())) {
            session.removeAttribute(PENDING);
            return null;
        }
        return p;
    }

    /** After a step: the next page, or -- every step done -- signed in and on to where they were going. */
    String advance(Pending pending, HttpServletRequest request, HttpServletResponse response) {
        LoginAccounts.LoginAccount account = accounts.findById(pending.accountId()).orElseThrow();
        String next = nextStep(account, pending);
        if (next != null) {
            request.getSession().setAttribute(PENDING, pending);
            return "redirect:" + next;
        }
        request.getSession().removeAttribute(PENDING);
        signIn(account, request, response);
        SavedRequest saved = requests.getRequest(request, response);
        return "redirect:" + (saved != null ? saved.getRedirectUrl() : "/");
    }

    /** Ends the steps: the person starts again from the sign-in page. */
    void abandon(HttpSession session) {
        session.removeAttribute(PENDING);
    }

    /** Everyone, staff, agents and customers alike, while the switch is on (2026-12-02); the e2e tester always. */
    boolean needsCode(LoginAccounts.LoginAccount account) {
        return codeOn || codeAlwaysFor.contains(account.username().toLowerCase());
    }

    /** Signed in now: a fresh session id, the signed-in context, and the session registered so closing can end it. */
    private void signIn(LoginAccounts.LoginAccount account, HttpServletRequest request, HttpServletResponse response) {
        User principal = (User) User.withUsername(account.username()).password(account.passwordHash())
            .authorities("ROLE_LOGIN").build();
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(
            principal, null, principal.getAuthorities());
        request.changeSessionId();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        SignInLimit.signedIn(request.getSession());
        sessions.registerNewSession(request.getSession().getId(), principal);
    }
}
