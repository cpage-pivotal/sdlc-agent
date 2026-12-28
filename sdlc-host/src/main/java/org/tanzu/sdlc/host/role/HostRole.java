package org.tanzu.sdlc.host.role;

import java.util.List;
import java.util.Locale;

/**
 * Which pipeline role a host plays. One codebase runs as three CF apps, and the role
 * decides whether its agents may only read, the broker systems the host asks a user's
 * delegation for, and whether runs need a JDK and Node.
 *
 * <p>
 * What the role's agents run on (their runtime, mode, permission policy and MCP servers)
 * is configuration, in {@code roles/<role>.yaml}.
 */
public enum HostRole {

	/** {@code sdlc-coder}: changes the run's branch; the host commits and pushes. */
	CODER(false, List.of("github"), true),

	/** {@code sdlc-reviewer}: reads a commit and reports findings. */
	REVIEWER(true, List.of("github"), false),

	/** {@code sdlc-deployer}: pushes a dev build through cloud-foundry-mcp, as the user. */
	DEPLOYER(false, List.of("github", "cloud-foundry"), true);

	private final boolean readOnly;

	private final List<String> brokerSystems;

	private final boolean toolchains;

	HostRole(boolean readOnly, List<String> brokerSystems, boolean toolchains) {
		this.readOnly = readOnly;
		this.brokerSystems = brokerSystems;
		this.toolchains = toolchains;
	}

	/**
	 * Whether the role's agents may only read. The host doesn't start with a configuration
	 * that would let them write ({@code RolePools}).
	 */
	public boolean readOnly() {
		return this.readOnly;
	}

	/** The broker's target systems a run needs the user to have granted. */
	public List<String> brokerSystems() {
		return this.brokerSystems;
	}

	/** Whether the role builds code, and so needs the JDK and Node the repository asks for. */
	public boolean needsToolchains() {
		return this.toolchains;
	}

	/** The CF app the role runs as, and the name its agent card gives. */
	public String appName() {
		return "sdlc-" + name().toLowerCase(Locale.ROOT);
	}

}
