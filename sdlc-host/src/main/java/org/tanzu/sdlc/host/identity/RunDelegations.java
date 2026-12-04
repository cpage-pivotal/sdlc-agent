package org.tanzu.sdlc.host.identity;

import java.time.Clock;
import java.time.Duration;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.mcp.McpCredentialsProvider;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.failure.TaskFailedException;

/**
 * The broker delegations of the runs on this host: one per user and run, exchanged from
 * the user's forwarded token for the systems this host's role needs, and kept until the
 * run is released. The delegation names this host's own identity (mTLS), so the broker
 * records that {@code sdlc-coder}, say, acted for the user.
 *
 * <p>
 * A broker answer a run can't go on without fails its A2A task with a reason: a system
 * the user hasn't granted is {@value #DELEGATION_REQUIRED}, with the broker's page to
 * grant it; a broker that can't be reached is {@value #BROKER_UNAVAILABLE}.
 */
public class RunDelegations {

	/** The failure code of a system the user hasn't granted to the broker yet. */
	public static final String DELEGATION_REQUIRED = "user_delegation_required";

	/** The failure code of a broker that failed to answer. */
	public static final String BROKER_UNAVAILABLE = "broker_unavailable";

	/** How long before it expires a delegation is replaced. */
	private static final Duration MARGIN = Duration.ofMinutes(2);

	private final @Nullable CredentialBroker broker;

	private final List<String> systems;

	private final Clock clock;

	private final Map<Key, CredentialBroker.Delegation> delegations = new ConcurrentHashMap<>();

	/**
	 * @param broker the broker, or null to run without credentials
	 * @param systems the systems every delegation covers: the role's
	 */
	public RunDelegations(@Nullable CredentialBroker broker, List<String> systems) {
		this(broker, systems, Clock.systemUTC());
	}

	RunDelegations(@Nullable CredentialBroker broker, List<String> systems, Clock clock) {
		this.broker = broker;
		this.systems = List.copyOf(systems);
		this.clock = clock;
	}

	/**
	 * Checks that the user has granted each system to the broker, exchanging their token
	 * for a delegation first if the run has none yet. Without a broker, there is nothing
	 * to check.
	 * @throws TaskFailedException {@value #DELEGATION_REQUIRED} for the first system not
	 * granted, {@value #BROKER_UNAVAILABLE} if the broker failed
	 */
	public void require(String runId, RunUser user, Collection<String> systems) {
		systems.forEach(system -> credential(runId, user, system));
	}

	/**
	 * The user's credential for a system, for the host's own calls (git, the CF API).
	 * @return the credential, empty when the host runs without a broker
	 * @throws TaskFailedException {@value #DELEGATION_REQUIRED} if the user hasn't granted
	 * it, {@value #BROKER_UNAVAILABLE} if the broker failed
	 */
	public Optional<CredentialBroker.ResourceAccessToken> credential(String runId, RunUser user, String system) {
		CredentialBroker broker = this.broker;
		if (broker == null) {
			return Optional.empty();
		}
		String delegation = delegation(runId, user);
		CredentialBroker.CredentialResponse response = call(() -> broker.requestAccess(system, delegation),
				"get the user's credential for '" + system + "'");
		return switch (response) {
			case CredentialBroker.ResourceAccessToken token -> Optional.of(token);
			case CredentialBroker.UserDelegationRequired required -> throw new TaskFailedException(
					DELEGATION_REQUIRED, "Grant '" + system + "' to the credential broker first: "
							+ required.brokerAuthorizationUrl());
		};
	}

	/**
	 * The MCP credentials of a run's agent: the broker's credential for each of the
	 * given servers, for the run's user, behind acp-spring's loopback proxy.
	 */
	public McpCredentialsProvider mcpCredentials(String runId, String userId, Collection<String> servers) {
		CredentialBroker broker = this.broker;
		if (broker == null || servers.isEmpty()) {
			return McpCredentialsProvider.none();
		}
		return new BrokerMcpCredentials(broker, userId, () -> current(runId, userId), servers, this.clock);
	}

	/**
	 * Forgets the run's delegations.
	 */
	public void release(String runId) {
		this.delegations.keySet().removeIf(key -> key.runId().equals(runId));
	}

	private Optional<String> current(String runId, String userId) {
		CredentialBroker.Delegation delegation = this.delegations.get(new Key(runId, userId));
		return Optional.ofNullable(delegation).filter(this::fresh).map(CredentialBroker.Delegation::token);
	}

	private String delegation(String runId, RunUser user) {
		CredentialBroker broker = this.broker;
		return this.delegations
			.compute(new Key(runId, user.id()),
					(key, existing) -> (existing != null && fresh(existing)) ? existing
							: call(() -> broker.createDelegation(user.accessToken(), this.systems),
									"exchange the user's token for a delegation"))
			.token();
	}

	private boolean fresh(CredentialBroker.Delegation delegation) {
		return delegation.expiresAt() == null || this.clock.instant().plus(MARGIN).isBefore(delegation.expiresAt());
	}

	private static <T> T call(Supplier<T> call, String what) {
		try {
			return call.get();
		}
		catch (CredentialBroker.BrokerException ex) {
			throw new TaskFailedException(new FailureReason(BROKER_UNAVAILABLE,
					"The credential broker failed to " + what + "."), ex);
		}
	}

	private record Key(String runId, String userId) {
	}

}
