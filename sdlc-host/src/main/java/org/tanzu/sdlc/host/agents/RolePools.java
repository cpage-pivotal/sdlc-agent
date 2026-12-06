package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.client.AcpHarnessClientPool;
import org.springaicommunity.acp.harness.config.AcpHarnessSettings;
import org.springaicommunity.acp.harness.config.McpServerSpec;
import org.springaicommunity.acp.harness.config.RuntimeOptions;
import org.springaicommunity.acp.harness.config.SkillSpec;
import org.springaicommunity.acp.harness.mcp.McpCredentialsProvider;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;

/**
 * Builds the agents' pool of a run: the bound harness properties are the template
 * (provider, model, timeout, environment policy, pool size, runtime options), narrowed
 * per run and role:
 * <ul>
 * <li>the workspace is the run's clone, and the runtime's home is the run's own;</li>
 * <li>the run's toolchain environment is merged into the runtime's tier-3 {@code env}
 * block, which every adapter applies last;</li>
 * <li>the role decides the MCP servers (the broker supplies their URL and the user's
 * credential), the mode and the permission policy; a goose that asks permission gets
 * a configuration of the run's own, which lets it load its skills
 * ({@link GoosePermissions}), and may run shell commands that only read the clone
 * ({@link ReadOnlyShell});</li>
 * <li>the agents get the role's skills ({@link SkillsProperties}), not the template's,
 * which would give every role the same ones;</li>
 * <li>sessions live as long as the run may stay idle, so the coder's session survives
 * the wait for an approval.</li>
 * </ul>
 */
public final class RolePools {

	private final HostRole role;

	private final AcpHarnessRuntime runtime;

	private final AcpProperties template;

	private final List<SkillSpec> skills;

	private final AgentConnector connector;

	public RolePools(HostRole role, AcpHarnessRuntime runtime, AcpProperties template, List<SkillSpec> skills,
			AgentConnector connector) {
		this.role = role;
		this.runtime = runtime;
		this.template = template;
		this.skills = List.copyOf(skills);
		this.connector = connector;
	}

	/**
	 * A pool for one run. Its connection starts on the first turn.
	 */
	public AcpHarnessClientPool create(Path workspace, Path runtimeHome, RunEnvironment environment,
			McpCredentialsProvider credentials, Duration sessionTtl) {
		AcpHarnessSettings settings = settings(workspace, runtimeHome, environment, credentials, sessionTtl);
		return new AcpHarnessClientPool(this.runtime.id(), settings,
				() -> this.connector.connect(this.runtime, settings), this.runtime.mcpScope());
	}

	AcpHarnessSettings settings(Path workspace, Path runtimeHome, RunEnvironment environment,
			McpCredentialsProvider credentials, Duration sessionTtl) {
		AcpProperties t = this.template;
		return AcpHarnessSettings.builder(this.runtime.id(), workspace.toAbsolutePath())
			.runtimeHome(runtimeHome)
			.timeout(t.timeout())
			.model(t.model())
			.provider(t.toProviderSpec())
			.mode(mode())
			.mcpServers(this.role.mcpServers().stream().<McpServerSpec>map(n -> McpServerSpec.Http.provided(n, Map.of())).toList())
			.skills(this.skills)
			.mcp(t.toMcpSettings().withCredentials(credentials))
			.permissions(permissions(workspace))
			.filesystem(t.toFileSystemAccess())
			.terminal(t.toTerminalAccess())
			.environment(t.toEnvironmentSettings())
			.onUnsupported(t.onUnsupported())
			.sessionTtl(sessionTtl)
			.pool(t.toPoolSettings())
			.protocol(t.toProtocolSettings())
			.runtimeOptions(runtimeOptions(environment, runtimeHome))
			.build();
	}

	/**
	 * What the role's agents run with, as the host's agent card says: the runtime, the
	 * template's model, the role's mode, permissions, skills and MCP servers.
	 */
	public AgentProfile profile() {
		List<String> skills = this.skills.stream().map(SkillSpec::name).toList();
		String skillsFrom = this.skills.stream()
			.<String>mapMulti((spec, from) -> {
				if (spec instanceof SkillSpec.Git git) {
					from.accept(git.url() + ((git.ref() != null) ? "@" + git.ref() : ""));
				}
			})
			.distinct()
			.collect(Collectors.collectingAndThen(Collectors.joining(", "), s -> s.isEmpty() ? null : s));
		return new AgentProfile(this.runtime.id(), blankToNull(this.template.model()), mode(),
				this.role.autoApprove() ? AgentProfile.Permissions.APPROVE
						: asksPermission() ? AgentProfile.Permissions.READ_ONLY : AgentProfile.Permissions.DENY,
				skills,
				skillsFrom, this.role.mcpServers());
	}

	/**
	 * Every request granted for a role that works unattended; for a goose that asks, its
	 * read-only shell commands ({@link ReadOnlyShell}); otherwise every request refused.
	 */
	private PermissionPolicy permissions(Path workspace) {
		if (this.role.autoApprove()) {
			return PermissionPolicy.autoApprove();
		}
		return asksPermission() ? new ReadOnlyShell(workspace.toAbsolutePath()) : PermissionPolicy.deny();
	}

	private @Nullable String mode() {
		return (this.role.mode() != null) ? this.role.mode() : blankToNull(this.template.mode());
	}

	private static @Nullable String blankToNull(@Nullable String value) {
		return (value == null || value.isBlank()) ? null : value;
	}

	/** Whether the role's agent is goose and asks before the tools it may not run. */
	private boolean asksPermission() {
		return "goose".equals(this.runtime.id()) && !this.role.autoApprove();
	}

	/**
	 * The template's options for the runtime, with the run's environment added to their
	 * {@code env} block, and for a goose that asks permission, its own configuration
	 * ({@link GoosePermissions}).
	 */
	private RuntimeOptions runtimeOptions(RunEnvironment environment, Path runtimeHome) {
		Map<String, Object> options = new HashMap<>(this.template.runtimes().getOrDefault(this.runtime.id(), Map.of()));
		Map<String, String> env = new LinkedHashMap<>(RuntimeOptions.of(options).textSection("env"));
		env.putAll(environment.values());
		if (asksPermission()) {
			env.putAll(GoosePermissions.write(runtimeHome));
		}
		if (!env.isEmpty()) {
			options.put("env", env);
		}
		return RuntimeOptions.of(options);
	}

}
