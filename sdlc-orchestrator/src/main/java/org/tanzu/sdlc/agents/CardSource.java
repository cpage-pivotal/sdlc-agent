package org.tanzu.sdlc.agents;

import java.net.URI;

import org.a2aproject.sdk.spec.AgentCard;

/**
 * Reads a host's agent card.
 */
@FunctionalInterface
public interface CardSource {

	/** Where an A2A agent serves its card, below its base URL. */
	String AGENT_CARD_PATH = "/.well-known/agent-card.json";

	/**
	 * The card of the host at the given base URL.
	 * @throws RuntimeException if the host doesn't answer, or not with a card
	 */
	AgentCard card(URI baseUrl);

}
