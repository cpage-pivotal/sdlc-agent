package org.tanzu.sdlc.broker;

import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * An app's delegations from the broker, each kept until shortly before it expires.
 *
 * @param <K> what an app has one delegation for, such as a user
 */
public final class DelegationCache<K> {

	/** How long before it expires a delegation is replaced. */
	static final Duration MARGIN = Duration.ofMinutes(2);

	private final CredentialBroker broker;

	private final Clock clock;

	private final Map<K, CredentialBroker.Delegation> delegations = new ConcurrentHashMap<>();

	public DelegationCache(CredentialBroker broker, Clock clock) {
		this.broker = broker;
		this.clock = clock;
	}

	/**
	 * The key's delegation token, exchanged now if there is none or it is about to expire.
	 * Two callers at once make one exchange.
	 * @param userJwt the user's token, asked for only when there is an exchange to make
	 * @param systems the systems a new delegation covers
	 * @throws CredentialBroker.BrokerException if the broker failed
	 */
	public String get(K key, Supplier<String> userJwt, List<String> systems) {
		return this.delegations
			.compute(key, (k, existing) -> (existing != null && fresh(existing)) ? existing
					: this.broker.createDelegation(userJwt.get(), systems))
			.token();
	}

	/**
	 * The key's delegation token, if there is one that isn't about to expire.
	 */
	public Optional<String> peek(K key) {
		return Optional.ofNullable(this.delegations.get(key))
			.filter(this::fresh)
			.map(CredentialBroker.Delegation::token);
	}

	/** Forgets the delegations of the keys that match. */
	public void removeIf(Predicate<K> keys) {
		this.delegations.keySet().removeIf(keys);
	}

	private boolean fresh(CredentialBroker.Delegation delegation) {
		return delegation.expiresAt() == null || this.clock.instant().plus(MARGIN).isBefore(delegation.expiresAt());
	}

}
