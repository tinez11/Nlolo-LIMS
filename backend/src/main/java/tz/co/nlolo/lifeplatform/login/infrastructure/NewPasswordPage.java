package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

/**
 * "Choose your own password" (2026-12-01): after a temporary password -- and, for staff, after the texted code -- the
 * person chooses their own before they are signed in (SignInSteps). The rules are Passwords'.
 */
@Controller
class NewPasswordPage {

    static final String PATH = SignInPage.PATH + "/new-password";

    private final SignInSteps steps;
    private final Passwords passwords;
    private final LoginAccounts accounts;

    NewPasswordPage(SignInSteps steps, Passwords passwords, LoginAccounts accounts) {
        this.steps = steps;
        this.passwords = passwords;
        this.accounts = accounts;
    }

    @GetMapping(PATH)
    String show(HttpServletRequest request, Model model) {
        SignInSteps.Pending pending = steps.pending(request.getSession());
        if (pending == null) return "redirect:" + SignInPage.PATH;
        if (!PATH.equals(steps.nextStep(pending))) return "redirect:" + SignInPage.PATH;
        model.addAttribute("mode", "temporary");
        model.addAttribute("action", PATH);
        model.addAttribute("broken", List.of());
        model.addAttribute("mismatch", false);
        model.addAttribute("username", pending.username());
        return "login/new-password";
    }

    @PostMapping(PATH)
    String choose(@RequestParam String password, @RequestParam String confirm, HttpServletRequest request,
                  HttpServletResponse response, Model model) {
        SignInSteps.Pending pending = steps.pending(request.getSession());
        if (pending == null) return "redirect:" + SignInPage.PATH;
        // Only someone whose earlier steps are done gets here: a staff member's code comes first.
        if (!PATH.equals(steps.nextStep(pending))) return "redirect:" + SignInPage.PATH;
        List<Passwords.Broken> broken = passwords.check(pending.accountId(), pending.username(), password);
        boolean mismatch = !password.equals(confirm);
        if (!broken.isEmpty() || mismatch) {
            model.addAttribute("mode", "temporary");
            model.addAttribute("action", PATH);
            model.addAttribute("broken", broken);
            model.addAttribute("mismatch", mismatch);
            model.addAttribute("username", pending.username());
            return "login/new-password";
        }
        passwords.setOwn(accounts.findById(pending.accountId()).orElseThrow(), password);
        return steps.advance(pending, request, response);
    }
}
