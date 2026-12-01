package tz.co.nlolo.lifeplatform;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Which sign-in manages the logins, until Authentik is removed (2026-12-01, .scratch/own-java-login). One switch: when
 * the tokens the backend trusts are its own ({@code app.security.issuer} equals {@code app.login.issuer}), logins are
 * managed by our own sign-in; otherwise by Authentik. Each login adapter carries one of the two annotations below, so
 * exactly one adapter of each kind exists. Both go when Authentik does (ticket 12).
 */
public final class OwnSignIn {

    private OwnSignIn() {}

    static final String ON = "'${app.security.issuer}' == '${app.login.issuer}'";
    static final String OFF = "'${app.security.issuer}' != '${app.login.issuer}'";

    /** Present only while our own sign-in is in use. */
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.RUNTIME)
    @ConditionalOnExpression(ON)
    public @interface InUse {}

    /** Present only while Authentik is in use. */
    @Target(ElementType.TYPE)
    @Retention(RetentionPolicy.RUNTIME)
    @ConditionalOnExpression(OFF)
    public @interface AuthentikInUse {}
}
