package org.tanzu.sdlc.contract;

import java.util.Arrays;
import java.util.List;

/**
 * The roles of the pipeline's agent hosts, one CF app each.
 */
public enum Role {

	/** Implements the plan on the run's branch, commits and pushes. */
	CODER("sdlc-coder", BrokerSystems.GITHUB),

	/** Read-only: the security and the standards reviews. */
	REVIEWER("sdlc-reviewer", BrokerSystems.GITHUB),

	/** Builds and pushes a dev deployment of the change. */
	DEPLOYER("sdlc-deployer", BrokerSystems.GITHUB, BrokerSystems.CLOUD_FOUNDRY);

	private final String appName;

	private final List<String> brokerSystems;

	Role(String appName, String... brokerSystems) {
		this.appName = appName;
		this.brokerSystems = List.of(brokerSystems);
	}

	/**
	 * The host's CF app, which is also its agent card's name.
	 */
	public String appName() {
		return this.appName;
	}

	/**
	 * The {@link BrokerSystems} the host acts on for the user, who must have granted them.
	 */
	public List<String> brokerSystems() {
		return this.brokerSystems;
	}

	/**
	 * The systems a whole run needs: every role's.
	 */
	public static List<String> allBrokerSystems() {
		return Arrays.stream(values()).flatMap(role -> role.brokerSystems.stream()).distinct().toList();
	}

}
