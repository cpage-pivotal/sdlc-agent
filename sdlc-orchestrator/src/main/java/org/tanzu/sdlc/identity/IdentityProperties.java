package org.tanzu.sdlc.identity;

import java.util.List;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.BrokerSystems;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How users sign in, and which broker systems the orchestrator uses.
 *
 * @param issuerUri the OIDC issuer ({@code OIDC_ISSUER_URI}), the same one the broker and
 * the hosts trust
 * @param clientId the orchestrator's client ({@code OIDC_CLIENT_ID}); the hosts accept only
 * tokens whose {@code azp} is this client
 * @param clientSecret its secret ({@code OIDC_CLIENT_SECRET})
 * @param scopes the scopes asked for at sign-in. Add {@code offline_access} if runs should
 * outlive the user's SSO session: the refresh token is then not bound to it.
 * @param allowedEmails who may use the app, by their verified email
 * ({@code SDLC_ALLOWED_EMAILS}, comma-separated); nobody if empty
 * @param brokerSystems the systems the orchestrator's own delegation covers: GitHub, for
 * issues, the diff and the pull request
 */
@ConfigurationProperties("sdlc.identity")
public record IdentityProperties(@Nullable String issuerUri, @Nullable String clientId, @Nullable String clientSecret,
		@DefaultValue({ "openid", "profile", "email" }) List<String> scopes,
		@DefaultValue List<String> allowedEmails,
		@DefaultValue(BrokerSystems.GITHUB) List<String> brokerSystems) {

}
