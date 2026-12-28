package org.tanzu.sdlc.contract;

import java.util.Locale;

/**
 * The names of the hosts' ACP agents, each of which names the agent's session in a run
 * and its instructions. An {@link AgentQuestion} says by name which agent it is for.
 */
public final class AgentNames {

	public static final String CODER = "coder";

	public static final String DEPLOYER = "deployer";

	private AgentNames() {
	}

	/** The agent of a kind of review, e.g. {@code security-reviewer}. */
	public static String reviewer(ReviewKind kind) {
		return kind.name().toLowerCase(Locale.ROOT) + "-reviewer";
	}

}
