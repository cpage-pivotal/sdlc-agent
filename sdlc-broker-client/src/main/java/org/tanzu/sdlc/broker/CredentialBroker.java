package org.tanzu.sdlc.broker;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import org.jspecify.annotations.Nullable;

/**
 * The Agent Credential Broker calls the sdlc apps make.
 * <p>
 * A delegation token is created per user (and, on a host, per run) from the user's OIDC
 * access token, and is then exchanged for a short-lived resource credential per target
 * system, which the broker answers together with the MCP server URL that credential is
 * good for.
 */
public interface CredentialBroker {

	/**
	 * RFC 8693 token exchange: the user's JWT for a delegation token scoped to
	 * {@code allowedSystems}. The delegation names the caller's own workload identity (its
	 * mTLS certificate) as the agent acting for the user.
	 */
	Delegation createDelegation(String userJwt, List<String> allowedSystems);

	/**
	 * A credential for {@code targetSystem} on behalf of whoever the delegation token
	 * names.
	 */
	CredentialResponse requestAccess(String targetSystem, String delegationToken);

	/**
	 * Whether the user the delegation names has granted each of its systems to the
	 * broker, without asking for any credential.
	 * @return each system of the delegation, {@code true} when granted
	 */
	Map<String, Boolean> grants(String delegationToken);

	record Delegation(String token, @Nullable Instant expiresAt) {

		/**
		 * Never the token.
		 */
		@Override
		public String toString() {
			return "Delegation[expiresAt=" + this.expiresAt + "]";
		}

	}

	@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
	@JsonSubTypes({ @JsonSubTypes.Type(value = ResourceAccessToken.class, name = "resource_access_token"),
			@JsonSubTypes.Type(value = UserDelegationRequired.class, name = "user_delegation_required") })
	sealed interface CredentialResponse permits ResourceAccessToken, UserDelegationRequired {

	}

	/**
	 * @param mcpServerUrl where the credential is good for; the broker is the source of
	 * truth for it
	 */
	record ResourceAccessToken(String token, @Nullable Instant expiresAt, String headerName, String headerValue,
			@Nullable String mcpServerUrl) implements CredentialResponse {

		/**
		 * Never the token.
		 */
		@Override
		public String toString() {
			return "ResourceAccessToken[expiresAt=" + this.expiresAt + ", mcpServerUrl=" + this.mcpServerUrl + "]";
		}

	}

	/**
	 * The user has not granted this system yet; {@code brokerAuthorizationUrl} is where
	 * they can, relative to the broker's own address.
	 */
	record UserDelegationRequired(String targetSystem, String brokerAuthorizationUrl) implements CredentialResponse {

		/**
		 * Where the user grants the system, resolved against the broker's address a
		 * browser reaches.
		 */
		public URI grantUrl(String brokerPublicUrl) {
			return grantUrl(brokerPublicUrl, this.brokerAuthorizationUrl);
		}

		/**
		 * A grant page path the broker answered, resolved against its address a browser
		 * reaches; the broker's own {@code /grants} page when there is no path.
		 */
		public static URI grantUrl(String brokerPublicUrl, @Nullable String path) {
			URI base = URI.create(brokerPublicUrl.endsWith("/") ? brokerPublicUrl : brokerPublicUrl + "/");
			String relative = (path == null || path.isBlank()) ? "grants" : path.replaceFirst("^/+", "");
			return base.resolve(relative);
		}

	}

	record TokenExchangeResponse(@JsonProperty("access_token") String accessToken,
			@JsonProperty("issued_token_type") String issuedTokenType, @JsonProperty("token_type") String tokenType,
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
