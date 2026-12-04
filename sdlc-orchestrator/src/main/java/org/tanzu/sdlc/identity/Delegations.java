package org.tanzu.sdlc.identity;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.tanzu.sdlc.broker.CredentialBroker;

/**
 * The orchestrator's broker delegations: one per user and set of systems, exchanged from
 * the user's current access token and kept until shortly before it expires. Each names
 * the orchestrator's own instance identity as the agent acting for the user.
 */
final class Delegations {

	/** How long before it expires a delegation is replaced. */
	private static final Duration MARGIN = Duration.ofMinutes(2);

	private final CredentialBroker broker;

	private final UserTokens tokens;

	private final Clock clock;

	private final Map<Key, CredentialBroker.Delegation> delegations = new ConcurrentHashMap<>();

	Delegations(CredentialBroker broker, UserTokens tokens, Clock clock) {
		this.broker = broker;
		this.tokens = tokens;
		this.clock = clock;
	}

	/**
	 * The user's delegation for the systems, exchanged now if there is none or it is about
	 * to expire.
	 * @throws SignInRequiredException if the user has no token to exchange
	 * @throws BrokerUnavailableException if the broker failed
	 */
	String delegation(String userId, List<String> systems) {
		return this.delegations
			.compute(new Key(userId, List.copyOf(systems)),
					(key, existing) -> (existing != null && fresh(existing)) ? existing
							: call(() -> this.broker.createDelegation(this.tokens.accessToken(userId), key.systems()),
									"exchange your token for a delegation"))
			.token();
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

	private boolean fresh(CredentialBroker.Delegation delegation) {
		return delegation.expiresAt() == null || this.clock.instant().plus(MARGIN).isBefore(delegation.expiresAt());
	}

	private record Key(String userId, List<String> systems) {
	}

}
