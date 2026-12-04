package org.tanzu.sdlc.host.identity;

import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.util.Assert;

/**
 * Accepts only tokens the orchestrator obtained: their {@code azp} (authorized party)
 * must be its client id. A user's token from any other client of the same issuer, which
 * the broker would also accept as a subject token, is refused here.
 */
public final class AuthorizedParty implements OAuth2TokenValidator<Jwt> {

	static final String CLAIM = "azp";

	private final String clientId;

	public AuthorizedParty(String clientId) {
		Assert.hasText(clientId, "clientId must not be empty");
		this.clientId = clientId;
	}

	@Override
	public OAuth2TokenValidatorResult validate(Jwt token) {
		if (this.clientId.equals(token.getClaimAsString(CLAIM))) {
			return OAuth2TokenValidatorResult.success();
		}
		return OAuth2TokenValidatorResult.failure(new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN,
				"The token was not issued to the orchestrator", null));
	}

}
