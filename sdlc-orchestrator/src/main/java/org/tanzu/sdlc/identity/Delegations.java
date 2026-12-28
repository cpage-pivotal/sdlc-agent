package org.tanzu.sdlc.identity;

import java.time.Clock;
import java.util.List;
import java.util.function.Supplier;

import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.broker.DelegationCache;

/**
 * The orchestrator's broker delegations: one per user and set of systems, exchanged from
 * the user's current access token and kept until shortly before it expires. Each names
 * the orchestrator's own instance identity as the agent acting for the user.
 */
final class Delegations {

	private final UserTokens tokens;

	private final DelegationCache<Key> delegations;

	Delegations(CredentialBroker broker, UserTokens tokens, Clock clock) {
		this.tokens = tokens;
		this.delegations = new DelegationCache<>(broker, clock);
	}

	/**
	 * The user's delegation for the systems, exchanged now if there is none or it is about
	 * to expire.
	 * @throws SignInRequiredException if the user has no token to exchange
	 * @throws BrokerUnavailableException if the broker failed
	 */
	String delegation(String userId, List<String> systems) {
		Key key = new Key(userId, List.copyOf(systems));
		return call(() -> this.delegations.get(key, () -> this.tokens.accessToken(userId), key.systems()),
				"exchange your token for a delegation");
	}

	/**
	 * Calls the broker, which may fail.
	 * @throws BrokerUnavailableException if it did
	 */
	static <T> T call(Supplier<T> call, String what) {
		try {
			return call.get();
		}
		catch (CredentialBroker.BrokerException ex) {
			throw new BrokerUnavailableException("The credential broker failed to " + what + ".", ex);
		}
	}

	private record Key(String userId, List<String> systems) {
	}

}
