package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.LocaleResolver;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import org.springframework.web.servlet.i18n.CookieLocaleResolver;
import org.springframework.web.servlet.i18n.LocaleChangeInterceptor;

import java.time.Duration;
import java.util.Locale;

/**
 * The sign-in page (2026-12-01): ONE page, username and password together (the user's decision). Every refusal reads
 * the same -- a wrong username, a wrong password, a closed or locked login -- so the page never tells which part was
 * wrong. The look is the approved "Security print" draft (.scratch/own-java-login/drafts).
 *
 * <p>English or Swahili: {@code ?lang=sw} or {@code ?lang=en} sets a cookie, which every later login page reads;
 * without one, the browser's own language decides, falling back to English.
 */
@Controller
class SignInPage {

    static final String PATH = "/login";
    static final String LAST_USERNAME = SignInPage.class.getName() + ".LAST_USERNAME";

    @GetMapping(PATH)
    String signIn(@RequestParam(required = false) String error, HttpSession session, Model model) {
        Object username = session.getAttribute(LAST_USERNAME);
        session.removeAttribute(LAST_USERNAME);
        model.addAttribute("refused", error != null);
        model.addAttribute("username", error != null && username != null ? username : "");
        return "login/sign-in";
    }

    /** What every sign-in page's foot shows: the number to call for help (SUPPORT_PHONE), none when not set. */
    @org.springframework.web.bind.annotation.ControllerAdvice(basePackageClasses = SignInPage.class)
    static class EveryPage {

        private final String supportPhone;

        EveryPage(@Value("${app.support-phone:}") String supportPhone) {
            this.supportPhone = supportPhone;
        }

        @org.springframework.web.bind.annotation.ModelAttribute("supportPhone")
        String supportPhone() {
            return supportPhone;
        }
    }

    @Configuration
    static class Languages implements WebMvcConfigurer {

        static final Locale SWAHILI = Locale.forLanguageTag("sw");

        @Bean
        LocaleResolver localeResolver() {
            CookieLocaleResolver resolver = new CookieLocaleResolver("lp-lang");
            resolver.setDefaultLocaleFunction(request -> {
                Locale asked = request.getLocale();
                return asked != null && "sw".equals(asked.getLanguage()) ? SWAHILI : Locale.ENGLISH;
            });
            resolver.setCookieMaxAge(Duration.ofDays(365));
            resolver.setCookieSameSite("Lax");
            return resolver;
        }

        @Override
        public void addInterceptors(InterceptorRegistry registry) {
            LocaleChangeInterceptor change = new LocaleChangeInterceptor();
            change.setParamName("lang");
            registry.addInterceptor(change).addPathPatterns(PATH, PATH + "/**");
        }
    }
}
