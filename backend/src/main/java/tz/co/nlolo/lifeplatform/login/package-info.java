/**
 * Our own sign-in (2026-12-01, .scratch/own-java-login): Spring Authorization Server inside the backend, replacing
 * Authentik. It holds the logins, issues the console's tokens, and serves the sign-in pages.
 *
 * <p>It depends on no other module: a login is looked up before anyone is signed in, and the token it issues carries
 * what the rest of the platform reads (workspaces, tenant, party, home branch, job roles). The resource server in
 * {@code iam} reads those tokens with this module's keys, in process.
 */
@org.springframework.modulith.ApplicationModule
package tz.co.nlolo.lifeplatform.login;
