package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;

/**
 * A runtime the roles' agents can run on, with what the host relies on beyond acp-spring's
 * adapter of it: how its agents are held to reading only, how they answer questions, and
 * how they name what they do. Everything the host knows of one runtime is in its
 * implementation, so that the rest of the host needn't ask which one it has.
 */
interface AgentRuntime {

	/** acp-spring's adapter, which starts the runtime's process. */
	AcpHarnessRuntime harness();

	/** The runtime's id, e.g. {@code goose}. */
	default String id() {
		return harness().id();
	}

	/**
	 * Whether agents with this configuration ask before they write, and are refused.
	 * False unless that is certain: a role that may only read depends on it.
	 */
	boolean readOnly(AcpProperties template);

	/**
	 * Whether the runtime's agents ask the host before a tool they may not run on their
	 * own, so that one whose requests aren't all granted can still read.
	 */
	boolean asksPermission();

	/**
	 * The permissions of a role's agents when their requests aren't all granted.
	 * @param workspace the run's clone
	 */
	PermissionPolicy restrictedPermissions(Path workspace);

	/**
	 * What the runtime's environment block needs beyond the run's.
	 * @param env the environment block so far
	 * @param runtimeHome the runtime's home for the run
	 * @param granted whether the host grants the agents' every request
	 */
	Map<String, String> environment(Map<String, String> env, Path runtimeHome, boolean granted);

	/**
	 * The session mode a question's fork runs in, which is what holds it to reading only,
	 * or null when the runtime has none: its agents then can't be asked questions.
	 */
	@Nullable String questionMode();

	/**
	 * What a question's fork may do when it asks.
	 * @param workspace the run's clone
	 */
	PermissionPolicy questionPermissions(Path workspace);

	/**
	 * What a question's fork is told of the tools it can use.
	 * @param mcpServers the names of the role's MCP servers
	 */
	String questionTools(List<String> mcpServers);

	/**
	 * The title of the call that loads a skill, or null when the host doesn't know how the
	 * runtime titles one, and so can't tell that a skill was loaded.
	 */
	@Nullable String skillLoadTitle(String skill);

}
