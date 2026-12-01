package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.authentication.AccountStatusUserDetailsChecker;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.authentication.WebAuthenticationDetails;

import java.util.UUID;

/**
 * The ONLY way a password is checked (2026-12-01, ticket 05). It is the application's single AuthenticationProvider bean
 * and there is no UserDetailsService bean: were a plain password check registered too, Spring would quietly try it after
 * a lock refused, and the lock would be worth nothing.
 *
 * <p>Every refusal is the same {@link BadCredentialsException}, so the sign-in page shows one message for a wrong
 * username, a wrong password, a closed login and a locked one. And they take as long as each other:
 * <ul>
 *   <li>a locked login's password is never checked, but a password is still hashed;</li>
 *   <li>an unknown username is hashed against a dummy (Spring's own guard);</li>
 *   <li>a closed login is judged only AFTER its password, never before (Spring's default checks status first, which
 *   answers a closed login faster than an open one).</li>
 * </ul>
 */
public class LockingAuthenticationProvider implements AuthenticationProvider {

    private static final String SAME_FOR_EVERY_REFUSAL = "Bad credentials";

    private final DaoAuthenticationProvider passwords;
    private final LoginAccounts accounts;
    private final SignInEvents events;
    private final PasswordEncoder encoder;
    private final String dummyHash;

    public LockingAuthenticationProvider(LoginAccounts accounts, SignInEvents events, PasswordEncoder encoder) {
        this.accounts = accounts;
        this.events = events;
        this.encoder = encoder;
        this.dummyHash = encoder.encode(UUID.randomUUID().toString());
        this.passwords = new DaoAuthenticationProvider(encoder);
        this.passwords.setUserDetailsService(username -> accounts.findByUsername(username)
            .filter(a -> a.passwordHash() != null)
            .map(a -> User.withUsername(a.username()).password(a.passwordHash()).disabled(!a.active())
                .authorities("ROLE_LOGIN").build())
            .orElseThrow(() -> new UsernameNotFoundException("unknown")));
        // Status after the password, never before.
        this.passwords.setPreAuthenticationChecks(user -> {});
        this.passwords.setPostAuthenticationChecks(new AccountStatusUserDetailsChecker());
    }

    @Override
    public Authentication authenticate(Authentication authentication) {
        String username = authentication.getName();
        String ip = authentication.getDetails() instanceof WebAuthenticationDetails d ? d.getRemoteAddress() : null;
        UUID accountId = accounts.findByUsername(username).map(LoginAccounts.LoginAccount::accountId).orElse(null);
        if (events.isLocked(username)) {
            encoder.matches(String.valueOf(authentication.getCredentials()), dummyHash);
            events.record(username, accountId, SignInEvents.Kind.REFUSED_LOCKED, ip);
            throw new BadCredentialsException(SAME_FOR_EVERY_REFUSAL);
        }
        try {
            Authentication result = passwords.authenticate(authentication);
            events.record(username, accountId, SignInEvents.Kind.SIGNED_IN, ip);
            return result;
        } catch (AuthenticationException e) {
            events.record(username, accountId, SignInEvents.Kind.FAILED, ip);
            throw new BadCredentialsException(SAME_FOR_EVERY_REFUSAL);
        }
    }

    @Override
    public boolean supports(Class<?> authentication) {
        return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
    }
}
