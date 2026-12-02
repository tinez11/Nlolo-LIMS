package tz.co.nlolo.lifeplatform.login.infrastructure;

import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.security.core.session.SessionRegistryImpl;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.OidcScopes;
import org.springframework.security.oauth2.core.oidc.endpoint.OidcParameterNames;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.security.oauth2.server.authorization.JdbcOAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2AuthorizationService;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configurers.OAuth2AuthorizationServerConfigurer;
import org.springframework.security.oauth2.server.authorization.settings.AuthorizationServerSettings;
import org.springframework.security.oauth2.server.authorization.settings.ClientSettings;
import org.springframework.security.oauth2.server.authorization.settings.TokenSettings;
import org.springframework.security.oauth2.server.authorization.token.DelegatingOAuth2TokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.JwtEncodingContext;
import org.springframework.security.oauth2.server.authorization.token.JwtGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2AccessTokenGenerator;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenCustomizer;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.authentication.SimpleUrlAuthenticationFailureHandler;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.security.web.session.HttpSessionEventPublisher;
import org.springframework.security.web.util.matcher.MediaTypeRequestMatcher;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.UUID;

/**
 * Our own sign-in (2026-12-01, .scratch/own-java-login): Spring Authorization Server inside the backend.
 *
 * <p><b>One origin.</b> The issuer is the console's own address. The console's web server (Vite in dev, Caddy on the
 * server) forwards the sign-in paths -- {@code /oauth2/*}, {@code /.well-known/*}, {@code /connect/*},
 * {@code /userinfo} and {@code /login*} -- to this backend with the browser's Host kept, so every address the server
 * builds is the console's, the console needs no CORS, and there is no second sign-in domain to run.
 *
 * <p><b>Three filter chains, in order.</b> The authorization server's endpoints (1), the sign-in page (2), and the
 * platform's API, which stays {@code iam.infrastructure.SecurityConfig}'s stateless resource server (last, unordered).
 * The first two keep a session: the sign-in itself lives in it, never a token.
 *
 * <p>Behaviour carried over from Authentik: access tokens live 5 minutes, refresh tokens 30 idle minutes (each refresh
 * gives a fresh one -- rotation, new here and approved by the user), and a sign-in lasts at most 10 hours: the server
 * holds that limit itself ({@link SignInLimit}), and the console also caps itself from the {@code auth_time} in its ID
 * token ({@code sessionCap.ts}).
 */
@Configuration
public class AuthorizationServerConfig {

    /** The workspaces a token may name; the backend's WorkspaceFilter reads them from {@code roles}. */
    static final String CLAIM_ROLES = "roles";

    @Bean
    @Order(1)
    SecurityFilterChain authorizationServerChain(HttpSecurity http, RegisteredClientRepository clients,
                                                 SessionRegistry sessions) throws Exception {
        OAuth2AuthorizationServerConfigurer server = new OAuth2AuthorizationServerConfigurer();
        http
            .securityMatcher(server.getEndpointsMatcher())
            // A sign-in older than 10 hours gets no new code: the password is asked again (SignInLimit).
            .addFilterBefore(new SignInLimit(), SecurityContextHolderFilter.class)
            // A session ended by closing the login is refused here too, so it can't be used to get a new code.
            .sessionManagement(s -> s.maximumSessions(-1).sessionRegistry(sessions).expiredUrl(SignInPage.PATH))
            .with(server, s -> s
                .oidc(Customizer.withDefaults())
                .clientAuthentication(c -> c
                    .authenticationConverters(list -> list.add(0, new PublicClientRefresh.Converter()))
                    .authenticationProviders(list -> list.add(0, new PublicClientRefresh.Provider(clients)))))
            .authorizeHttpRequests(a -> a.anyRequest().authenticated())
            .csrf(c -> c.ignoringRequestMatchers(server.getEndpointsMatcher()))
            // Someone not signed in who opens the authorize address in a browser goes to the sign-in page.
            .exceptionHandling(e -> e.defaultAuthenticationEntryPointFor(
                new LoginUrlAuthenticationEntryPoint(SignInPage.PATH), new MediaTypeRequestMatcher(MediaType.TEXT_HTML)));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain signInPageChain(HttpSecurity http, SessionRegistry sessions, SignInSteps steps)
            throws Exception {
        SimpleUrlAuthenticationFailureHandler failure = new SimpleUrlAuthenticationFailureHandler(SignInPage.PATH + "?error") {
            @Override
            public void onAuthenticationFailure(HttpServletRequest request, jakarta.servlet.http.HttpServletResponse response,
                                                org.springframework.security.core.AuthenticationException exception)
                    throws java.io.IOException, jakarta.servlet.ServletException {
                // The username stays in the field after a refusal; the password never does.
                request.getSession().setAttribute(SignInPage.LAST_USERNAME, request.getParameter("username"));
                super.onAuthenticationFailure(request, response, exception);
            }
        };
        http
            // The sign-in pages, and the error page of a request made to any sign-in address (ticket 10): without it the
            // /error dispatch fell to the API's chain and every sign-in error came out as a bare 401.
            .securityMatchers(m -> m.requestMatchers(SignInPage.PATH, SignInPage.PATH + "/**")
                .requestMatchers(SignInErrorPage.SIGN_IN_ERRORS))
            .addFilterBefore(new SignInLimit(), SecurityContextHolderFilter.class)
            .authorizeHttpRequests(a -> a.anyRequest().permitAll())
            // Every sign-in session is registered, so closing a login can end it (LoginAdministrationService).
            .sessionManagement(s -> s.maximumSessions(-1).sessionRegistry(sessions).expiredUrl(SignInPage.PATH))
            // The dev token endpoint is called by scripts, which hold no form token; it exists only in dev (DevTokens).
            .csrf(c -> c.ignoringRequestMatchers(DevTokens.PATH))
            // A form sent after its session ended -- the page left open too long, or a release restarted the backend --
            // carries a form token nobody knows any more. Back to the same page to try again, never an error page
            // (found by the user testing, 2026-12-02: "Sign-in error ... 403").
            .exceptionHandling(e -> e.accessDeniedHandler((request, response, denied) -> {
                if (denied instanceof org.springframework.security.web.csrf.CsrfException) {
                    // The page's own path on this address (no query): nowhere a request could point elsewhere.
                    response.sendRedirect(request.getRequestURI());
                } else {
                    new org.springframework.security.web.access.AccessDeniedHandlerImpl()
                        .handle(request, response, denied);
                }
            }))
            .formLogin(f -> f
                .loginPage(SignInPage.PATH)
                .loginProcessingUrl(SignInPage.PATH)
                .successHandler(steps)
                .failureHandler(failure));
        return http.build();
    }

    /** The console: a public client (no secret) signing in with PKCE. */
    @Bean
    RegisteredClientRepository registeredClients(
            @Value("${app.login.client-id}") String clientId,
            @Value("${app.login.redirect-uris}") String redirectUris) {
        RegisteredClient.Builder console = RegisteredClient.withId(UUID.nameUUIDFromBytes(clientId.getBytes()).toString())
            .clientId(clientId)
            .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
            .scope(OidcScopes.OPENID)
            .scope(OidcScopes.PROFILE)
            .scope("offline_access")
            .scope("lifeplatform")
            .clientSettings(ClientSettings.builder().requireProofKey(true).requireAuthorizationConsent(false).build())
            .tokenSettings(TokenSettings.builder()
                .accessTokenTimeToLive(Duration.ofMinutes(5))
                .refreshTokenTimeToLive(Duration.ofMinutes(30))
                .reuseRefreshTokens(false)
                .build());
        Arrays.stream(redirectUris.split(",")).map(String::strip).filter(s -> !s.isEmpty()).forEach(uri -> {
            console.redirectUri(uri);
            console.postLogoutRedirectUri(uri);
            // The pages a sign-out lands on (ticket 09), on the same address: the only other places it may send anyone.
            String origin = java.net.URI.create(uri).resolve("/").toString().replaceAll("/$", "");
            console.postLogoutRedirectUri(origin + SignOutPages.SIGNED_OUT);
            console.postLogoutRedirectUri(origin + SignOutPages.SESSION_ENDED);
        });
        return new InMemoryRegisteredClientRepository(console.build());
    }

    @Bean
    AuthorizationServerSettings authorizationServerSettings(@Value("${app.login.issuer}") String issuer) {
        return AuthorizationServerSettings.builder().issuer(issuer).build();
    }

    /** Authorizations -- and with them every live refresh token -- survive a restart. */
    @Bean
    OAuth2AuthorizationService authorizationService(JdbcTemplate jdbc, RegisteredClientRepository clients) {
        return new JdbcOAuth2AuthorizationService(jdbc, clients);
    }

    /** Public keys only, for the JWKS endpoint and for the backend's own token checks. */
    @Bean
    JWKSource<SecurityContext> jwkSource(SigningKeys keys) {
        return keys.verificationSource();
    }

    @Bean
    OAuth2TokenGenerator<?> tokenGenerator(SigningKeys keys, OAuth2TokenCustomizer<JwtEncodingContext> claims) {
        JwtGenerator jwt = new JwtGenerator(new NimbusJwtEncoder(keys.signingSource()));
        jwt.setJwtCustomizer(claims);
        return new DelegatingOAuth2TokenGenerator(jwt, new OAuth2AccessTokenGenerator(), new PublicClientRefresh.Generator());
    }

    /**
     * What the platform reads from a token, exactly as Authentik's {@code lifeplatform} scope gave it: the login's id
     * as {@code sub}, its workspaces as {@code roles}, its tenant, party, home branch and job roles. A closed login gets
     * no new token, so closing one signs its holder out at their next refresh, within 5 minutes.
     */
    @Bean
    OAuth2TokenCustomizer<JwtEncodingContext> tokenClaims(LoginAccounts accounts) {
        return context -> {
            boolean access = OAuth2TokenType.ACCESS_TOKEN.equals(context.getTokenType());
            boolean id = OidcParameterNames.ID_TOKEN.equals(context.getTokenType().getValue());
            if (!access && !id) return;
            // No refresh past 10 hours from the sign-in the authorization came from (SignInLimit): the refresh-token
            // chain ends there, whatever holds it.
            if (AuthorizationGrantType.REFRESH_TOKEN.equals(context.getAuthorizationGrantType())) {
                OidcIdToken idToken = context.getAuthorization() == null ? null
                    : java.util.Optional.ofNullable(context.getAuthorization().getToken(OidcIdToken.class))
                        .map(t -> t.getToken()).orElse(null);
                Instant authTime = idToken == null ? null : idToken.getAuthenticatedAt();
                if (!SignInLimit.refreshAllowed(authTime, Instant.now())) {
                    throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT);
                }
            }
            LoginAccounts.LoginAccount account = accounts.findByUsername(context.getPrincipal().getName())
                .filter(LoginAccounts.LoginAccount::active)
                .orElseThrow(() -> new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_GRANT));
            var claims = context.getClaims();
            claims.subject(account.accountId().toString());
            platformClaims(account).forEach(claims::claim);
        };
    }

    /**
     * The platform's own claims for a login, in one place so a dev token (DevTokens) carries exactly what a real one
     * does. ArrayList, never List.of/toList(): the claims are stored with the authorization and read back through
     * Spring Security's Jackson allowlist, which refuses the JDK's immutable list classes -- every refresh failed until
     * this (found 2026-12-01).
     */
    static java.util.Map<String, Object> platformClaims(LoginAccounts.LoginAccount account) {
        java.util.Map<String, Object> claims = new java.util.LinkedHashMap<>();
        claims.put(CLAIM_ROLES, new ArrayList<>(account.workspaces()));
        claims.put("tenant_id", account.tenantId().toString());
        if (account.partyId() != null) claims.put("party_id", account.partyId().toString());
        if (account.homeBranch() != null) claims.put("home_branch", account.homeBranch());
        if (!account.jobRoles().isEmpty()) claims.put("job_roles", new ArrayList<>(account.jobRoles()));
        claims.put("preferred_username", account.username());
        claims.put("name", account.displayName());
        return claims;
    }

    /**
     * The one way a password is checked, with the lockout in front of it (ticket 05). Deliberately the only
     * AuthenticationProvider bean, and no UserDetailsService bean exists: a second, plain password check would be tried
     * by Spring after the lock refused. LockingAuthenticationProviderTest pins that there is exactly one.
     */
    @Bean
    LockingAuthenticationProvider signInPasswords(LoginAccounts accounts, SignInEvents events, PasswordEncoder encoder) {
        return new LockingAuthenticationProvider(accounts, events, encoder);
    }

    /** bcrypt for new passwords; the {id} prefix lets a later algorithm be added without resetting anyone. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    /** Lets the ID token carry {@code sid} and {@code auth_time}, and lets sign-out end the right session. */
    @Bean
    SessionRegistry sessionRegistry() {
        return new SessionRegistryImpl();
    }

    @Bean
    HttpSessionEventPublisher httpSessionEventPublisher() {
        return new HttpSessionEventPublisher();
    }
}
