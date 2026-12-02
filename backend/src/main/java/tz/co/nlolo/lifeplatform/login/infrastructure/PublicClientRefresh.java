package tz.co.nlolo.lifeplatform.login.infrastructure;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.keygen.Base64StringKeyGenerator;
import org.springframework.security.crypto.keygen.StringKeyGenerator;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2RefreshToken;
import org.springframework.security.oauth2.core.endpoint.OAuth2ParameterNames;
import org.springframework.security.oauth2.core.endpoint.PkceParameterNames;
import org.springframework.security.oauth2.server.authorization.OAuth2TokenType;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenContext;
import org.springframework.security.oauth2.server.authorization.token.OAuth2TokenGenerator;
import org.springframework.security.web.authentication.AuthenticationConverter;

import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Refresh tokens for the console (2026-12-01).
 *
 * <p>The console is a browser app: a public client, with no secret, signing in with PKCE. Spring Authorization Server
 * 1.3 issues no refresh token to a public client and accepts no client authentication without a secret except PKCE's,
 * which only the code exchange carries. The console renews its access token silently with a refresh token, as it did
 * with Authentik, so the three pieces here allow exactly that and nothing wider:
 * <ul>
 *   <li>{@link Generator}: a refresh token for the authorization-code grant and on every refresh;</li>
 *   <li>{@link Converter}: a request to refresh or revoke that names a client and carries no secret and no PKCE
 *   verifier is a public client's;</li>
 *   <li>{@link Provider}: that client is accepted only if it is registered for {@code none} authentication.</li>
 * </ul>
 * Refresh tokens ROTATE (the client's token settings, {@code reuseRefreshTokens(false)}): each refresh issues a new
 * one and the old stops working, so a stolen refresh token dies at the real user's next renewal. This is the OAuth 2.0
 * security best current practice for public clients.
 */
final class PublicClientRefresh {

    private PublicClientRefresh() {}

    static final class Generator implements OAuth2TokenGenerator<OAuth2RefreshToken> {

        private final StringKeyGenerator keys = new Base64StringKeyGenerator(Base64.getUrlEncoder().withoutPadding(), 96);

        @Override
        public OAuth2RefreshToken generate(OAuth2TokenContext context) {
            if (!OAuth2TokenType.REFRESH_TOKEN.equals(context.getTokenType())) return null;
            Instant issuedAt = Instant.now();
            Instant expiresAt = issuedAt.plus(context.getRegisteredClient().getTokenSettings().getRefreshTokenTimeToLive());
            return new OAuth2RefreshToken(keys.generateKey(), issuedAt, expiresAt);
        }
    }

    static final class Converter implements AuthenticationConverter {

        @Override
        public Authentication convert(HttpServletRequest request) {
            if (!HttpMethod.POST.matches(request.getMethod())) return null;
            if (request.getHeader(HttpHeaders.AUTHORIZATION) != null) return null;
            boolean refresh = AuthorizationGrantType.REFRESH_TOKEN.getValue()
                .equals(request.getParameter(OAuth2ParameterNames.GRANT_TYPE));
            boolean revoke = request.getRequestURI().endsWith("/oauth2/revoke");
            if (!refresh && !revoke) return null;
            String[] clientIds = request.getParameterValues(OAuth2ParameterNames.CLIENT_ID);
            if (clientIds == null || clientIds.length != 1 || clientIds[0].isBlank()) return null;
            if (request.getParameter(OAuth2ParameterNames.CLIENT_SECRET) != null) return null;
            if (request.getParameter(PkceParameterNames.CODE_VERIFIER) != null) return null;
            Map<String, Object> extra = new HashMap<>();
            extra.put(OAuth2ParameterNames.GRANT_TYPE, refresh ? AuthorizationGrantType.REFRESH_TOKEN.getValue() : "revoke");
            return new OAuth2ClientAuthenticationToken(clientIds[0], ClientAuthenticationMethod.NONE, null, extra);
        }
    }

    static final class Provider implements AuthenticationProvider {

        private final RegisteredClientRepository clients;

        Provider(RegisteredClientRepository clients) {
            this.clients = clients;
        }

        @Override
        public Authentication authenticate(Authentication authentication) {
            OAuth2ClientAuthenticationToken token = (OAuth2ClientAuthenticationToken) authentication;
            if (!ClientAuthenticationMethod.NONE.equals(token.getClientAuthenticationMethod())) return null;
            // A code exchange (PKCE) is Spring's own PublicClientAuthenticationProvider's to judge.
            if (!token.getAdditionalParameters().containsKey(OAuth2ParameterNames.GRANT_TYPE)) return null;
            RegisteredClient client = clients.findByClientId(String.valueOf(token.getPrincipal()));
            if (client == null || !client.getClientAuthenticationMethods().contains(ClientAuthenticationMethod.NONE)) {
                throw new OAuth2AuthenticationException(OAuth2ErrorCodes.INVALID_CLIENT);
            }
            return new OAuth2ClientAuthenticationToken(client, ClientAuthenticationMethod.NONE, null);
        }

        @Override
        public boolean supports(Class<?> authentication) {
            return OAuth2ClientAuthenticationToken.class.isAssignableFrom(authentication);
        }
    }
}
