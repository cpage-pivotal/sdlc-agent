package org.tanzu.sdlc.host.identity;

import org.jspecify.annotations.Nullable;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Whose tokens the host accepts.
 *
 * @param issuerUri the OIDC issuer users log in with ({@code OIDC_ISSUER_URI}), the
 * same one the credential broker trusts
 * @param orchestratorClientId the only client whose tokens are accepted, as their
 * {@code azp} claim ({@code SDLC_ORCHESTRATOR_CLIENT_ID}): a user's token obtained by
 * any other client is refused
 */
@ConfigurationProperties("sdlc.identity")
public record IdentityProperties(@Nullable String issuerUri, @DefaultValue("sdlc-agent") String orchestratorClientId) {

}
