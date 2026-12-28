package org.tanzu.sdlc.contract;

/**
 * The systems the credential broker holds a user's grants for, by the broker's names,
 * which are also the names of their MCP servers.
 */
public final class BrokerSystems {

	public static final String GITHUB = "github";

	public static final String CLOUD_FOUNDRY = "cloud-foundry";

	private BrokerSystems() {
	}

}
