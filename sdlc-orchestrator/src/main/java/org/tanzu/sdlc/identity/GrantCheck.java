package org.tanzu.sdlc.identity;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.broker.CredentialBroker;

/**
 * The pre-flight of a run: has the user granted the credential broker every system the
 * pipeline's hosts need ({@code github}, {@code cloud-foundry})? A host that finds a
 * system missing mid-run fails its task as {@value GrantRequiredException#CODE}; asking
 * first saves the user a run that can't finish, and gives them the page to fix it.
 *
 * <p>
 * It also makes sure the user's token can be refreshed, since a run forwards it to every
 * host.
 */
public class GrantCheck {

	private final UserTokens tokens;

	private final @Nullable CredentialBroker broker;

	private final @Nullable Delegations delegations;

	private final List<String> systems;

	private final String brokerUrl;

	GrantCheck(UserTokens tokens, @Nullable CredentialBroker broker, @Nullable Delegations delegations,
			List<String> systems, String brokerUrl) {
		this.tokens = tokens;
		this.broker = broker;
		this.delegations = delegations;
		this.systems = List.copyOf(systems);
		this.brokerUrl = brokerUrl;
	}

	/**
	 * Which of the systems a run needs the user has granted.
	 * @throws SignInRequiredException if the user's token can't be refreshed
	 * @throws BrokerUnavailableException if the broker failed
	 */
	public Grants status(String userId) {
		this.tokens.accessToken(userId);
		CredentialBroker broker = this.broker;
		Delegations delegations = this.delegations;
		if (broker == null || delegations == null) {
			return new Grants(false, Map.of(), null);
		}
		String delegation = delegations.delegation(userId, this.systems);
		Map<String, Boolean> granted = Delegations.call(() -> broker.grants(delegation), "tell which systems you granted");
		Map<String, Boolean> systems = new LinkedHashMap<>();
		this.systems.forEach(system -> systems.put(system, Boolean.TRUE.equals(granted.get(system))));
		return new Grants(true, systems, grantUrl());
	}

	/**
	 * Checks that a run can start for the user.
	 * @throws GrantRequiredException naming every system not granted
	 * @throws SignInRequiredException if the user's token can't be refreshed
	 * @throws BrokerUnavailableException if the broker failed
	 */
	public void require(String userId) {
		Grants grants = status(userId);
		if (!grants.ready()) {
			throw new GrantRequiredException(grants.missing(this.systems), grantUrl());
		}
	}

	private URI grantUrl() {
		return CredentialBroker.UserDelegationRequired.grantUrl(this.brokerUrl, null);
	}

}
