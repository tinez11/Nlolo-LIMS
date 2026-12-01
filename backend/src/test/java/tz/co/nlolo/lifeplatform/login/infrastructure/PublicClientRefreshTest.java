package tz.co.nlolo.lifeplatform.login.infrastructure;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.ClientAuthenticationMethod;
import org.springframework.security.oauth2.core.OAuth2AuthenticationException;
import org.springframework.security.oauth2.server.authorization.authentication.OAuth2ClientAuthenticationToken;
import org.springframework.security.oauth2.server.authorization.client.InMemoryRegisteredClientRepository;
import org.springframework.security.oauth2.server.authorization.client.RegisteredClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * The console renews its sign-in with a refresh token and no secret (2026-12-01). Only refresh and revoke requests from
 * a registered public client pass this way; everything else is left to Spring's own client authentication.
 */
class PublicClientRefreshTest {

    private static final RegisteredClient CONSOLE = RegisteredClient.withId("console")
        .clientId("lifeplatform-spa")
        .clientAuthenticationMethod(ClientAuthenticationMethod.NONE)
        .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
        .authorizationGrantType(AuthorizationGrantType.REFRESH_TOKEN)
        .redirectUri("http://localhost:5173/")
        .build();

    private static final RegisteredClient CONFIDENTIAL = RegisteredClient.withId("server")
        .clientId("a-server")
        .clientSecret("{noop}secret")
        .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
        .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
        .build();

    private final PublicClientRefresh.Converter converter = new PublicClientRefresh.Converter();
    private final PublicClientRefresh.Provider provider =
        new PublicClientRefresh.Provider(new InMemoryRegisteredClientRepository(CONSOLE, CONFIDENTIAL));

    private static MockHttpServletRequest tokenRequest(String grantType, String clientId) {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/oauth2/token");
        request.addParameter("grant_type", grantType);
        if (clientId != null) request.addParameter("client_id", clientId);
        request.addParameter("refresh_token", "r");
        return request;
    }

    @Test
    void aRefreshFromThePublicConsoleIsAuthenticated() {
        Authentication converted = converter.convert(tokenRequest("refresh_token", "lifeplatform-spa"));
        Authentication authenticated = provider.authenticate(converted);

        assertThat(authenticated).isInstanceOf(OAuth2ClientAuthenticationToken.class);
        assertThat(((OAuth2ClientAuthenticationToken) authenticated).getRegisteredClient().getClientId())
            .isEqualTo("lifeplatform-spa");
        assertThat(authenticated.isAuthenticated()).isTrue();
    }

    @Test
    void aRevokeFromThePublicConsoleIsAuthenticated() {
        MockHttpServletRequest revoke = new MockHttpServletRequest("POST", "/oauth2/revoke");
        revoke.addParameter("client_id", "lifeplatform-spa");
        revoke.addParameter("token", "r");

        assertThat(provider.authenticate(converter.convert(revoke)).isAuthenticated()).isTrue();
    }

    @Test
    void aCodeExchangeIsLeftToSpringsPkceCheck() {
        MockHttpServletRequest exchange = tokenRequest("authorization_code", "lifeplatform-spa");
        exchange.addParameter("code_verifier", "v");

        assertThat(converter.convert(exchange)).isNull();
    }

    @Test
    void aRequestWithASecretOrAnAuthorizationHeaderIsLeftAlone() {
        MockHttpServletRequest withSecret = tokenRequest("refresh_token", "a-server");
        withSecret.addParameter("client_secret", "secret");
        MockHttpServletRequest withHeader = tokenRequest("refresh_token", "a-server");
        withHeader.addHeader("Authorization", "Basic YTpi");

        assertThat(converter.convert(withSecret)).isNull();
        assertThat(converter.convert(withHeader)).isNull();
    }

    @Test
    void aRefreshNamingNoClientIsLeftAlone() {
        assertThat(converter.convert(tokenRequest("refresh_token", null))).isNull();
    }

    @Test
    void aConfidentialClientCannotRefreshWithoutItsSecret() {
        Authentication converted = converter.convert(tokenRequest("refresh_token", "a-server"));

        assertThatThrownBy(() -> provider.authenticate(converted)).isInstanceOf(OAuth2AuthenticationException.class);
    }

    @Test
    void anUnknownClientIsRefused() {
        Authentication converted = converter.convert(tokenRequest("refresh_token", "nobody"));

        assertThatThrownBy(() -> provider.authenticate(converted)).isInstanceOf(OAuth2AuthenticationException.class);
    }
}
