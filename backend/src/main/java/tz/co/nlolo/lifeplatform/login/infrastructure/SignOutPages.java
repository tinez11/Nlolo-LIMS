package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

/**
 * Where a sign-out lands (2026-12-01, ticket 09): "You're signed out" after Sign out, "Your session has ended" after the
 * console's 10-hour cap. By then the console has revoked its tokens and the sign-in session is over (Spring
 * Authorization Server's end-session endpoint, given the console's ID token); these pages only say so, and offer to
 * log in again.
 */
@Controller
class SignOutPages {

    static final String SIGNED_OUT = SignInPage.PATH + "/signed-out";
    static final String SESSION_ENDED = SignInPage.PATH + "/session-ended";

    @GetMapping(SIGNED_OUT)
    String signedOut(Model model) {
        model.addAttribute("which", "signed-out");
        return "login/notice";
    }

    @GetMapping(SESSION_ENDED)
    String sessionEnded(Model model) {
        model.addAttribute("which", "session-ended");
        return "login/notice";
    }
}
