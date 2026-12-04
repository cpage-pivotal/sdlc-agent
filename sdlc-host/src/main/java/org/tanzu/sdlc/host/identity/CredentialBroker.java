package org.tanzu.sdlc.host.identity;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.time.Instant;
import java.util.List;

/**
 * The two Agent Credential Broker calls this application makes.
 * <p>
 * A delegation token is created once per user and run from the user's OIDC access token, and
 * is then exchanged for a short-lived resource credential per target system — which the broker
 * answers together with the MCP server URL that credential is good for.
 */
public interface CredentialBroker {

	/**
	 * RFC 8693 token exchange: the user's JWT for a delegation token scoped to {@code allowedSystems}.
	 */
	Delegation createDelegation(String userJwt, List<String> allowedSystems);

	/**
	 * A credential for {@code targetSystem} on behalf of whoever the delegation token names.
	 */
	CredentialResponse requestAccess(String targetSystem, String delegationToken);

	record Delegation(String token, Instant expiresAt) {
	}

	@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
	@JsonSubTypes({
			@JsonSubTypes.Type(value = ResourceAccessToken.class, name = "resource_access_token"),
			@JsonSubTypes.Type(value = UserDelegationRequired.class, name = "user_delegation_required")
	})
	sealed interface CredentialResponse permits ResourceAccessToken, UserDelegationRequired {
	}

	/**
	 * @param mcpServerUrl where the credential is good for; the broker is the source of truth for it
	 */
	record ResourceAccessToken(String token, Instant expiresAt, String headerName, String headerValue,
							   String mcpServerUrl) implements CredentialResponse {
	}

	/**
	 * The user has not granted this system yet; {@code brokerAuthorizationUrl} is where they can.
	 */
	record UserDelegationRequired(String targetSystem, String brokerAuthorizationUrl) implements CredentialResponse {
	}

	record TokenExchangeResponse(
			@JsonProperty("access_token") String accessToken,
			@JsonProperty("issued_token_type") String issuedTokenType,
			@JsonProperty("token_type") String tokenType,
			@JsonProperty("expires_in") long expiresIn) {
	}

	class BrokerException extends RuntimeException {

		public BrokerException(String message) {
			super(message);
		}

		public BrokerException(String message, Throwable cause) {
			super(message, cause);
		}
	}
}
