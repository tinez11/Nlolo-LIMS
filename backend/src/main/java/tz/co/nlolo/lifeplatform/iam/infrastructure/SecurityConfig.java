package tz.co.nlolo.lifeplatform.iam.infrastructure;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.oauth2.server.authorization.config.annotation.web.configuration.OAuth2AuthorizationServerConfiguration;
import jakarta.servlet.Filter;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.AuthenticationManagerResolver;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimNames;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationProvider;
import org.springframework.security.oauth2.server.resource.web.authentication.BearerTokenAuthenticationFilter;
import org.springframework.security.oauth2.server.resource.web.BearerTokenResolver;
import org.springframework.security.oauth2.server.resource.web.DefaultBearerTokenResolver;
import org.springframework.security.web.SecurityFilterChain;
import tz.co.nlolo.lifeplatform.payment.infrastructure.MobileMoneyHmacFilter;

import java.util.Collection;
import java.util.List;

/**
 * JWT resource server for the one sign-in, Authentik's {@code lifeplatform} provider (one for everyone since
 * 2026-11-06, four Keycloak realms before -- see docs/04-api-contracts.md §3; Authentik since 2026-11-19). Each request
 * acts in one workspace (see {@link Workspace}) and gets that workspace's synthetic ROLE_REALM_<X> authority -- the names
 * every @PreAuthorize already reads. Job roles are never authorities (see authoritiesFor below).
 *
 * Decoders are constructed lazily (see lazyDecoder below): NimbusJwtDecoder.
 * withIssuerLocation(...).build() makes an EAGER HTTP call to the issuer's
 * OIDC discovery endpoint. If that ran at bean-creation time, the whole app
 * context would fail to start whenever the sign-in server is not answering yet
 * when the backend boots (it starts in parallel with it, in dev and on the server)
 * -- exactly the kind of boot-time crash M0's Task 10 had to fix once already
 * for a different dependency. Deferring the discovery call to first actual
 * token validation avoids re-introducing that failure mode.
 */
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public AuthenticationManagerResolver<HttpServletRequest> issuerAuthenticationManagerResolver(
            @Value("${app.security.issuer}") String issuer, @Value("${app.security.audience}") String audience,
            @Value("${app.login.issuer}") String ownIssuer, ObjectProvider<JWKSource<SecurityContext>> ownKeys) {
        // Our own sign-in (2026-12-01): when the tokens are this backend's own, they are checked with its own keys in
        // process -- no discovery call, nothing to wait for at start-up. Otherwise (Authentik, until the cut-over)
        // the issuer is asked for its keys over the network, lazily.
        JwtDecoder decoder = issuer.equals(ownIssuer) && ownKeys.getIfAvailable() != null
            ? ownDecoder(ownKeys.getIfAvailable(), issuer, audience)
            : lazyDecoder(issuer, audience);
        // Per request, because the authorities depend on the request's X-Workspace header. The decoder -- and with it
        // the issuer check that refuses a token from any other realm -- is shared.
        return request -> {
            String workspace = request.getHeader(Workspace.HEADER);
            JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
            converter.setJwtGrantedAuthoritiesConverter(jwt -> authoritiesFor(jwt, workspace));
            JwtAuthenticationProvider provider = new JwtAuthenticationProvider(decoder);
            provider.setJwtAuthenticationConverter(converter);
            AuthenticationManager manager = provider::authenticate;
            return manager;
        };
    }

    /** Tokens signed by this backend's own sign-in, checked against its keys with the same issuer and audience rules. */
    static JwtDecoder ownDecoder(JWKSource<SecurityContext> keys, String issuer, String audience) {
        NimbusJwtDecoder decoder = (NimbusJwtDecoder) OAuth2AuthorizationServerConfiguration.jwtDecoder(keys);
        decoder.setJwtValidator(validator(issuer, audience));
        return decoder;
    }

    private static DelegatingOAuth2TokenValidator<Jwt> validator(String issuer, String audience) {
        return new DelegatingOAuth2TokenValidator<>(
            JwtValidators.createDefaultWithIssuer(issuer),
            new JwtClaimValidator<List<String>>(JwtClaimNames.AUD, aud -> aud != null && aud.contains(audience)));
    }

    static JwtDecoder lazyDecoder(String issuer, String audience) {
        return new JwtDecoder() {
            private volatile JwtDecoder delegate;

            @Override
            public Jwt decode(String token) {
                JwtDecoder current = delegate;
                if (current == null) {
                    synchronized (this) {
                        current = delegate;
                        if (current == null) {
                            // withIssuerLocation(...).build() installs only the timestamp check: a token signed with
                            // the provider's key but naming any other issuer would pass. The issuer is checked here
                            // (2026-11-19, step 0 of the Authentik migration; SecurityConfigDecoderTest).
                            // The audience too (2026-11-19, Authentik cut-over ticket 01): every application of the same
                            // Authentik signs with keys this backend trusts, so the token must be meant for the console.
                            NimbusJwtDecoder built = NimbusJwtDecoder.withIssuerLocation(issuer).build();
                            built.setJwtValidator(validator(issuer, audience));
                            current = delegate = built;
                        }
                    }
                }
                return current.decode(token);
            }
        };
    }

    /**
     * The workspaces the token holds: Authentik's {@code roles} claim (2026-11-19), the person's workspace groups and
     * nothing else -- the provider's mapping filters out Authentik's own groups.
     */
    static List<String> workspaceRoles(Jwt jwt) {
        if (!(jwt.getClaims().get("roles") instanceof Collection<?> roles)) return List.of();
        return roles.stream().filter(String.class::isInstance).map(String.class::cast).toList();
    }

    /**
     * One {@code ROLE_REALM_<X>} for the request's workspace -- the names every {@code @PreAuthorize} already reads.
     * Job roles are never authorities: the platform's iam tables hold them (the token's job_roles claim is read once,
     * at a staff member's first sign-in -- AccessExpressions.identityOf). Nothing at all when the workspace cannot be
     * resolved; {@link WorkspaceFilter} then answers the request with why.
     */
    static Collection<GrantedAuthority> authoritiesFor(Jwt jwt, String workspaceHeader) {
        if (!(Workspace.resolve(workspaceRoles(jwt), workspaceHeader) instanceof Workspace.Resolution.Active active)) {
            return List.of();
        }
        return List.of(new SimpleGrantedAuthority("ROLE_REALM_" + active.workspace().marker()));
    }

    /**
     * {@code mobileMoneyHmacFilter} is injected as {@link Filter} (the generic servlet type), not
     * the concrete {@code payment.infrastructure.MobileMoneyHmacFilter}, resolved by bean name via
     * {@code @Qualifier} instead of by type. This is deliberate: {@code iam} declaring a field of
     * the concrete type would be a real compile-time dependency from this module onto an internal
     * (non-{@code api}) type of {@code payment}, which Spring Modulith's structural verification
     * (ModularityTests) treats as encapsulation breakage. {@code Filter} is a third-party
     * framework type, not part of any module, so this wiring creates no such dependency while
     * still resolving to the exact right bean at runtime -- {@code addFilterBefore} only needs a
     * {@link Filter} for its first argument anyway.
     *
     * <p>Review fix (I6): the {@code permitAll()} rule below references {@code MobileMoneyHmacFilter
     * .CALLBACK_PATH} instead of its own separately-hardcoded literal, so the two can never
     * silently diverge. This DOES import the concrete type, unlike the {@code Filter} bean
     * parameter above -- but only to read a {@code public static final String} compile-time
     * constant, which {@code javac} inlines at this usage site (JLS 13.4.9): the compiled
     * {@code SecurityConfig.class} carries no runtime reference to {@code MobileMoneyHmacFilter}
     * at all, so this does not reintroduce the encapsulation dependency the {@code Filter}/
     * {@code @Qualifier} wiring above was designed to avoid -- confirmed via {@code ModularityTests}
     * after this change, not assumed.
     */
    /**
     * Reads a sign-in token everywhere except the {@code /internal/} paths (2026-11-19, Authentik cut-over ticket 05).
     * Authentik calls those with a bearer secret of their own, which each endpoint checks; read as a sign-in token it
     * failed as a JWT and every call was refused with 401 before reaching the endpoint. Those paths are permitted
     * below and kept off the public address by Caddy.
     */
    static BearerTokenResolver bearerTokenResolver() {
        DefaultBearerTokenResolver standard = new DefaultBearerTokenResolver();
        return request -> request.getServletPath().startsWith("/internal/") ? null : standard.resolve(request);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
            HttpSecurity http,
            AuthenticationManagerResolver<HttpServletRequest> issuerAuthenticationManagerResolver,
            ObjectMapper objectMapper,
            @Qualifier("mobileMoneyHmacFilter") Filter mobileMoneyHmacFilter) throws Exception {
        http
            // Stateless, and it must never TOUCH a session either (2026-12-01, our own sign-in): the browser sends the
            // sign-in's session cookie (LP_SIGNIN, path /) with every API call, and session-fixation protection here
            // gave that session a new id on each authenticated call -- the sign-in then no longer matched its own ID
            // tokens, and sign-out was refused ("sid"). The API never uses a session; only the sign-in pages do.
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS)
                .sessionFixation(fixation -> fixation.none()))
            .csrf(csrf -> csrf.disable())
            .authorizeHttpRequests(authorize -> authorize
                // The two health GROUP paths are listed explicitly. management.endpoint.health
                // .probes.enabled=true creates /actuator/health/liveness and /readiness, but
                // neither is matched by the "/actuator/health" literal, so both were 401 -- which
                // made this branch's own deployment guidance ("move probes to 9090") wrong until
                // a review caught it. Two exact literals rather than "/actuator/health/**":
                // a prefix wildcard would also admit per-component paths (/actuator/health/db and
                // friends), and this file's convention throughout is an exact path, never a
                // prefix. Safe to permit: the health body carries no `components` block because
                // management.endpoint.health.show-details is left at its default of `never`.
                .requestMatchers("/actuator/health", "/actuator/health/liveness",
                                 "/actuator/health/readiness", "/actuator/info").permitAll()
                // Prometheus scrapes with no credentials at all (observability/prometheus.yml
                // declares no basic_auth/bearer_token) and cannot obtain or refresh a sign-in
                // JWT, so the scrape endpoint must be permitAll SOMEWHERE. What bounds it is
                // WHERE it exists, not this rule: application.yml binds actuator to its own port
                // 9090, and infra/docker-compose.yml publishes only 8080 to the host -- so this
                // rule can only ever take effect on a port that is unreachable from outside the
                // Docker network. On 8080 the endpoint is a 404 regardless of what is permitted
                // here, which ActuatorExposureTest asserts directly.
                //
                // A path literal, matching the two rules above, NOT EndpointRequest.to(...).
                // Determined empirically, not by preference: this chain does apply to the
                // management port (a scrape there returns 401 with WWW-Authenticate: Bearer,
                // i.e. this chain's own oauth2ResourceServer entry point, and health/info return
                // 200 via their path rules above) -- but an EndpointRequest matcher did NOT match
                // there and left the scrape 401. Scoped to this ONE path, deliberately not a
                // prefix wildcard and not toAnyEndpoint(), so that adding an entry to
                // application.yml's exposure allow-list can never also make it anonymously
                // readable. If management.endpoints.web.base-path is ever changed, this literal
                // must change with it -- ActuatorExposureTest fails loudly if it does not.
                .requestMatchers(HttpMethod.GET, "/actuator/prometheus").permitAll()
                // The mobile-money aggregator authenticates with its own HMAC signature scheme,
                // not a sign-in bearer token (openapi-payment.yaml declares security: [] for
                // this one path). It is permitAll HERE only because mobileMoneyHmacFilter runs
                // in front of it and fails closed -- this is not an unauthenticated endpoint,
                // it is a differently-authenticated one. Scoped to the exact path, never a
                // prefix wildcard.
                .requestMatchers(HttpMethod.POST, MobileMoneyHmacFilter.CALLBACK_PATH).permitAll()
                // Authentik saying a password changed, so the person is texted (2026-11-06; Authentik since 2026-11-19):
                // its own bearer secret, checked by PasswordChangedController before anything happens. Literal paths
                // rather than the controllers' constants, which would make iam depend on omnichannel internals.
                .requestMatchers(HttpMethod.POST, "/internal/password-changed").permitAll()
                // Authentik asking for a staff sign-in code to be texted (2026-11-14; Authentik since 2026-11-19): its
                // own bearer secret, checked by StaffSignInCodeController before anything happens.
                .requestMatchers(HttpMethod.POST, "/internal/staff-sign-in-code/sms").permitAll()
                // Could a code be sent now? Asked by Authentik before the code step (2026-11-19); same secret.
                .requestMatchers(HttpMethod.POST, "/internal/staff-sign-in-code/check").permitAll()
                // The public quote link (2026-11-02): open to anyone by design, and guarded inside instead -- a
                // Turnstile-checked visit, a signed visit token for pricing, rate limits, and the deployment's own
                // insurer as the tenant (omnichannel PublicAccess). Exact paths, never a /public/** prefix, so a
                // controller added under /public later is not opened by accident.
                .requestMatchers(HttpMethod.POST, "/public/visits").permitAll()
                .requestMatchers(HttpMethod.GET, "/public/products").permitAll()
                .requestMatchers(HttpMethod.POST, "/public/products/*/quote").permitAll()
                // Applying (2026-11-08): the wording, a texted code to confirm the phone, and the application itself.
                .requestMatchers(HttpMethod.GET, "/public/consent").permitAll()
                .requestMatchers(HttpMethod.POST, "/public/phone-codes").permitAll()
                .requestMatchers(HttpMethod.POST, "/public/phone-codes/check").permitAll()
                // The password reset page (2026-11-19): behind a visit, like the quote link's calls.
                .requestMatchers(HttpMethod.POST, "/public/password-reset").permitAll()
                .requestMatchers(HttpMethod.POST, "/public/password-reset/check").permitAll()
                .requestMatchers(HttpMethod.POST, "/public/applications").permitAll()
                .anyRequest().authenticated())
            .oauth2ResourceServer(oauth2 -> oauth2
                .bearerTokenResolver(bearerTokenResolver())
                .authenticationManagerResolver(issuerAuthenticationManagerResolver))
            .addFilterBefore(mobileMoneyHmacFilter, BearerTokenAuthenticationFilter.class)
            .addFilterAfter(new WorkspaceFilter(objectMapper), BearerTokenAuthenticationFilter.class)
            .addFilterAfter(new TenantContextFilter(objectMapper), WorkspaceFilter.class);
        return http.build();
    }
}
