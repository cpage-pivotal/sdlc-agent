package org.tanzu.sdlc.agents;

/**
 * The agent hosts a run calls, one CF app each.
 */
public enum Role {

	/** goose: implements the plan on the run's branch, commits and pushes. */
	CODER("sdlc-coder"),

	/** goose, read-only: the security and the standards reviews. */
	REVIEWER("sdlc-reviewer"),

	/** goose: builds and pushes a dev deployment of the change. */
	DEPLOYER("sdlc-deployer");

	private final String appName;

	Role(String appName) {
		this.appName = appName;
	}

	/**
	 * The host's CF app, which is also its agent card's name.
	 */
	public String appName() {
		return this.appName;
	}

}
