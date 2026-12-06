package org.tanzu.sdlc.host.agents;

import java.util.List;
import java.util.Locale;

import org.jspecify.annotations.Nullable;

/**
 * Which pipeline role a host plays. One codebase runs as three CF apps, and the role
 * decides the runtime, the broker systems the host asks a user's delegation for, the MCP
 * servers its agent gets, and whether runs need a JDK and Node.
 */
public enum HostRole {

	/** {@code sdlc-coder}: goose changes the run's branch; the host commits and pushes. */
	CODER("goose", null, true, List.of("github"), List.of(), true),

	/**
	 * {@code sdlc-reviewer}: goose in {@code smart_approve}, reads a commit and reports
	 * findings. In that mode goose runs read-only tools without asking (the clone, the
	 * skills) and asks before editing files, running commands or using an extension; the
	 * host grants only shell commands that read the clone ({@link ReadOnlyShell}) and
	 * refuses the rest. (Codex in plan mode was the
	 * first choice; it speaks only the Responses API, which Tanzu AI Models doesn't serve.)
	 */
	REVIEWER("goose", "smart_approve", false, List.of("github"), List.of(), false),

	/**
	 * {@code sdlc-deployer}: goose pushes a dev build through cloud-foundry-mcp, as the
	 * user.
	 */
	DEPLOYER("goose", null, true, List.of("github", "cloud-foundry"), List.of("cloud-foundry"), true);

	private final String runtimeId;

	private final @Nullable String mode;

	private final boolean autoApprove;

	private final List<String> brokerSystems;

	private final List<String> mcpServers;

	private final boolean toolchains;

	HostRole(String runtimeId, @Nullable String mode, boolean autoApprove, List<String> brokerSystems,
			List<String> mcpServers, boolean toolchains) {
		this.runtimeId = runtimeId;
		this.mode = mode;
		this.autoApprove = autoApprove;
		this.brokerSystems = brokerSystems;
		this.mcpServers = mcpServers;
		this.toolchains = toolchains;
	}

	/** The ACP runtime the role's agents run on. */
	public String runtimeId() {
		return this.runtimeId;
	}

	/** The session mode the role's agents run in, or null for the harness default. */
	public @Nullable String mode() {
		return this.mode;
	}

	/**
	 * Whether the agent's permission requests are granted: the coder and the deployer
	 * work unattended in their own container; a reviewer only reads.
	 */
	public boolean autoApprove() {
		return this.autoApprove;
	}

	/** The broker's target systems a run needs the user to have granted. */
	public List<String> brokerSystems() {
		return this.brokerSystems;
	}

	/**
	 * The MCP servers the role's agent gets, each a broker target system that supplies
	 * both the URL and the user's credential, behind acp-spring's loopback proxy.
	 */
	public List<String> mcpServers() {
		return this.mcpServers;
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
