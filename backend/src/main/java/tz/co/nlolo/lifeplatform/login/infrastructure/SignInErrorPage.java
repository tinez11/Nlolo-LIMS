package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.RequestDispatcher;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.web.servlet.error.ErrorViewResolver;
import org.springframework.http.HttpStatus;
import org.springframework.security.web.util.matcher.RequestMatcher;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.ModelAndView;

import java.security.SecureRandom;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * "Something went wrong" for the sign-in (2026-12-01, ticket 10; the approved error draft). An error on a sign-in
 * address -- a page, or the authorization server refusing a request -- shows the sign-in's own page with a short
 * reference, which is also logged beside the status and the address, so an administrator can find what happened.
 * Errors anywhere else (the API's JSON) are untouched.
 */
@Component
class SignInErrorPage implements ErrorViewResolver {

    private static final Logger log = LoggerFactory.getLogger(SignInErrorPage.class);
    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    /** The /error dispatch of a request that was made to a sign-in address: let through to this page. */
    static final RequestMatcher SIGN_IN_ERRORS = request ->
        "/error".equals(request.getServletPath()) && isSignInPath(originalPath(request));

    private final String supportPhone;
    private final SecureRandom random = new SecureRandom();

    SignInErrorPage(@Value("${app.support-phone:}") String supportPhone) {
        this.supportPhone = supportPhone;
    }

    @Override
    public ModelAndView resolveErrorView(HttpServletRequest request, HttpStatus status, Map<String, Object> model) {
        String path = originalPath(request);
        if (!isSignInPath(path)) return null;
        String reference = reference();
        Object error = request.getAttribute(RequestDispatcher.ERROR_EXCEPTION);
        log.warn("Sign-in error {}: {} on {}{}", reference, status.value(), path,
            error instanceof Throwable t ? " -- " + t : "");
        Map<String, Object> page = new HashMap<>();
        page.put("which", "error");
        page.put("reference", reference);
        page.put("supportPhone", supportPhone);
        return new ModelAndView("login/notice", page, status);
    }

    static boolean isSignInPath(String path) {
        if (path == null) return false;
        String p = path.toLowerCase(Locale.ROOT);
        return p.equals("/login") || p.startsWith("/login/") || p.startsWith("/oauth2/") || p.startsWith("/connect/")
            || p.equals("/userinfo") || p.startsWith("/.well-known/");
    }

    private static String originalPath(HttpServletRequest request) {
        Object uri = request.getAttribute(RequestDispatcher.ERROR_REQUEST_URI);
        return uri == null ? null : String.valueOf(uri);
    }

    /** LP-XXXX-XXXX: easy to read out on the phone, no 0/O or 1/I. */
    private String reference() {
        StringBuilder r = new StringBuilder("LP-");
        for (int i = 0; i < 8; i++) {
            if (i == 4) r.append('-');
            r.append(ALPHABET.charAt(random.nextInt(ALPHABET.length())));
        }
        return r.toString();
    }
}
