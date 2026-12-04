package org.tanzu.sdlc.identity;

import java.util.List;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.broker.CredentialBroker;

/**
 * The user's credentials for the orchestrator's own calls (GitHub: issues, the diff, the
 * pull request), from the broker, through the user's delegation to the orchestrator.
 * Asked for on each call, so a credential the broker refreshed or the user revoked takes
 * effect at once.
 */
public class UserCredentials {

	private final @Nullable Delegations delegations;

	private final @Nullable CredentialBroker broker;

	private final List<String> systems;

	private final String brokerUrl;

	/**
	 * @param delegations the user's delegations, null without a broker
	 * @param systems the systems the orchestrator's delegation covers
	 * @param brokerUrl where a browser reaches the broker
	 */
	UserCredentials(@Nullable CredentialBroker broker, @Nullable Delegations delegations, List<String> systems,
			String brokerUrl) {
		this.broker = broker;
		this.delegations = delegations;
		this.systems = List.copyOf(systems);
		this.brokerUrl = brokerUrl;
	}

	/**
	 * The user's credential for a system.
	 * @return the credential, empty when the orchestrator runs without a broker
	 * @throws GrantRequiredException if the user hasn't granted the system
	 * @throws SignInRequiredException if the user has no token to exchange
	 * @throws BrokerUnavailableException if the broker failed
	 * @throws IllegalArgumentException if the orchestrator's delegation doesn't cover the
	 * system
	 */
	public Optional<CredentialBroker.ResourceAccessToken> credential(String userId, String system) {
		CredentialBroker broker = this.broker;
		Delegations delegations = this.delegations;
		if (broker == null || delegations == null) {
			return Optional.empty();
		}
		if (!this.systems.contains(system)) {
			throw new IllegalArgumentException("The orchestrator's delegation does not cover '" + system + "'");
		}
		String delegation = delegations.delegation(userId, this.systems);
		return switch (Delegations.call(() -> broker.requestAccess(system, delegation),
				"get your credential for '" + system + "'")) {
			case CredentialBroker.ResourceAccessToken token -> Optional.of(token);
			case CredentialBroker.UserDelegationRequired required ->
				throw new GrantRequiredException(List.of(system), required.grantUrl(this.brokerUrl));
		};
	}

}
