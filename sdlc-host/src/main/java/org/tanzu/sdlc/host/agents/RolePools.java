package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import java.util.stream.Collectors;

import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.boot.AcpProperties.PermissionMode;
import org.springaicommunity.acp.harness.client.AcpHarnessClientPool;
import org.springaicommunity.acp.harness.config.AcpHarnessSettings;
import org.springaicommunity.acp.harness.config.McpServerSpec;
import org.springaicommunity.acp.harness.config.OnUnsupported;
import org.springaicommunity.acp.harness.config.RuntimeOptions;
import org.springaicommunity.acp.harness.config.SkillSpec;
import org.springaicommunity.acp.harness.mcp.McpCredentialsProvider;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;

import org.springframework.util.Assert;

/**
 * Builds the agents' pool of a run: the bound harness properties are the template
 * (the shared ones of {@code application.yaml} and the role's of
 * {@code roles/<role>.yaml}), narrowed per run:
 * <ul>
 * <li>the workspace is the run's clone, and the runtime's home is the run's own;</li>
 * <li>the run's toolchain environment is merged into the runtime's tier-3 {@code env}
 * block, which every adapter applies last;</li>
 * <li>the broker supplies the MCP servers' URL and the user's credential;</li>
 * <li>a goose whose requests are refused gets a configuration of the run's own, which
 * lets it load its skills ({@link GoosePermissions}), and may run shell commands that
 * only read the clone ({@link ReadOnlyShell});</li>
 * <li>the agents get the role's skills ({@link SkillsProperties}), not the template's,
 * which would give every role the same ones;</li>
 * <li>a question's fork is held to reading only, whatever the role's agents may do
 * ({@link QuestionPermissions}, {@link QuestionMode});</li>
 * <li>sessions live as long as the run may stay idle, so the coder's session survives
 * the wait for an approval.</li>
 * </ul>
 *
 * <p>
 * A role that may only read ({@link HostRole#readOnly()}) is refused a configuration that
 * would let its agents write.
 */
public final class RolePools {

	/** goose's modes that ask before a tool that writes. */
	private static final Set<String> ASKING_MODES = Set.of("smart_approve", "approve");

	private final AcpHarnessRuntime runtime;

	private final AcpProperties template;

	private final List<SkillSpec> skills;

	private final AgentConnector connector;

	public RolePools(HostRole role, AcpHarnessRuntime runtime, AcpProperties template, List<SkillSpec> skills,
			AgentConnector connector) {
		PermissionMode policy = template.permissions().policy();
		Assert.state(policy == PermissionMode.DENY || policy == PermissionMode.AUTO_APPROVE,
				() -> "spring.ai.acp.harness.permissions.policy must be deny or auto-approve, not " + policy);
		Assert.state(!role.readOnly() || readOnly(runtime, template),
				() -> role.appName() + " may only read, which takes goose in smart_approve or approve, with "
						+ "permissions.policy deny and on-unsupported fail (roles/" + role.name().toLowerCase(Locale.ROOT)
						+ ".yaml); it has " + runtime.id() + " in " + template.mode() + ", with " + policy + " and "
						+ template.onUnsupported());
		this.runtime = runtime;
		this.template = template;
		this.skills = List.copyOf(skills);
		this.connector = connector;
	}

	/**
	 * Whether agents with this configuration ask before they write, and are refused. Only
	 * goose's modes are known to, and only when a session that can't have the mode fails.
	 */
	private static boolean readOnly(AcpHarnessRuntime runtime, AcpProperties template) {
		return "goose".equals(runtime.id()) && template.mode() != null && ASKING_MODES.contains(template.mode())
				&& template.permissions().policy() == PermissionMode.DENY
				&& template.onUnsupported() == OnUnsupported.FAIL;
	}

	/**
	 * A pool for one run. Its connection starts on the first turn.
	 */
	public AcpHarnessClientPool create(Path workspace, Path runtimeHome, RunEnvironment environment,
			McpCredentialsProvider credentials, Duration sessionTtl) {
		// The policy tells the agents' sessions by the pool it is part of
		AtomicReference<@Nullable AcpHarnessClientPool> pool = new AtomicReference<>();
		return open(settings(workspace, runtimeHome, environment, credentials, sessionTtl, mode(),
				id -> agentSession(pool.get(), id)), pool);
	}

	/**
	 * A pool for one question to an agent with no session to fork: every session in it is
	 * held to reading only ({@link QuestionPermissions}). Its caller closes it.
	 * @throws IllegalStateException if the runtime has no {@link #questionMode()}
	 */
	public AcpHarnessClientPool createForQuestion(Path workspace, Path runtimeHome, McpCredentialsProvider credentials,
			Duration sessionTtl) {
		String mode = questionMode();
		Assert.state(mode != null, () -> this.runtime.id() + " has no mode that only reads");
		return open(settings(workspace, runtimeHome, RunEnvironment.none(), credentials, sessionTtl, mode, id -> false),
				new AtomicReference<>());
	}

	private AcpHarnessClientPool open(AcpHarnessSettings settings, AtomicReference<@Nullable AcpHarnessClientPool> ref) {
		AcpHarnessClientPool pool = new AcpHarnessClientPool(this.runtime.id(), settings,
				() -> this.connector.connect(this.runtime, settings), this.runtime.mcpScope());
		ref.set(pool);
		return pool;
	}

	/**
	 * The names of the MCP servers the role's agents get, each a broker target system.
	 */
	public List<String> mcpServers() {
		return this.template.toMcpServerSpecs().stream().map(McpServerSpec::name).toList();
	}

	/** The mode a question's fork must run in, or null when the runtime has none. */
	public @Nullable String questionMode() {
		return QuestionMode.of(this.runtime.id());
	}

	/** What a question's fork is told of the tools it can use. */
	public String questionTools() {
		if ("opencode".equals(this.runtime.id())) {
			return "You have three tools here: read, glob and grep.";
		}
		String shell = "Your shell runs only commands that read your working directory: `git log`, `git show`, "
				+ "`git diff`, `git grep`, `rg`, `cat`, `head`, `tail`, `ls`, `find` and `wc`.";
		return (mcpServers().contains("cloud-foundry"))
				? shell + " Of the `cloud-foundry` tools, only these run: " + QuestionPermissions.CLOUD_FOUNDRY_READS.stream()
					.sorted()
					.map(tool -> "`" + tool + "`")
					.collect(Collectors.joining(", ")) + ". Look things up with them rather than answer from memory: "
						+ "the environment may have changed. Every other tool is refused."
				: shell + " Every other tool is refused, so don't try it.";
	}

	private static boolean agentSession(@Nullable AcpHarnessClientPool pool, String sessionId) {
		return pool != null && pool.sessions()
			.open()
			.stream()
			.anyMatch(session -> session.sessionId().equals(sessionId)
					&& !session.name().startsWith(RunTurns.QUESTION_PREFIX));
	}

	AcpHarnessSettings settings(Path workspace, Path runtimeHome, RunEnvironment environment,
			McpCredentialsProvider credentials, Duration sessionTtl) {
		return settings(workspace, runtimeHome, environment, credentials, sessionTtl, mode(), id -> true);
	}

	private AcpHarnessSettings settings(Path workspace, Path runtimeHome, RunEnvironment environment,
			McpCredentialsProvider credentials, Duration sessionTtl, @Nullable String mode,
			Predicate<String> agentSession) {
		AcpProperties t = this.template;
		return AcpHarnessSettings.builder(this.runtime.id(), workspace.toAbsolutePath())
			.runtimeHome(runtimeHome)
			.timeout(t.timeout())
			.model(t.model())
			.provider(t.toProviderSpec())
			.mode(mode)
			.mcpServers(t.toMcpServerSpecs())
			.skills(this.skills)
			.mcp(t.toMcpSettings().withCredentials(credentials))
			.permissions(new QuestionPermissions(permissions(workspace), new ReadOnlyShell(workspace.toAbsolutePath()),
					agentSession))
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
	 * What the role's agents run with, as the host's agent card says: their runtime,
	 * model, mode, permissions, skills and MCP servers.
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
				autoApprove() ? AgentProfile.Permissions.APPROVE
						: asksPermission() ? AgentProfile.Permissions.READ_ONLY : AgentProfile.Permissions.DENY,
				skills,
				skillsFrom, mcpServers());
	}

	/**
	 * Every request granted for a role that works unattended; for a goose that asks, its
	 * read-only shell commands ({@link ReadOnlyShell}); otherwise every request refused.
	 */
	private PermissionPolicy permissions(Path workspace) {
		if (autoApprove()) {
			return PermissionPolicy.autoApprove();
		}
		return asksPermission() ? new ReadOnlyShell(workspace.toAbsolutePath()) : PermissionPolicy.deny();
	}

	private @Nullable String mode() {
		return blankToNull(this.template.mode());
	}

	/** Whether the agent's permission requests are all granted, rather than refused. */
	private boolean autoApprove() {
		return this.template.permissions().policy() == PermissionMode.AUTO_APPROVE;
	}

	private static @Nullable String blankToNull(@Nullable String value) {
		return (value == null || value.isBlank()) ? null : value;
	}

	/** Whether the role's agent is goose and asks before the tools it may not run. */
	private boolean asksPermission() {
		return "goose".equals(this.runtime.id()) && !autoApprove();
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
		if ("opencode".equals(this.runtime.id())) {
			env.put(QuestionMode.OPENCODE_CONFIG, QuestionMode.openCodeConfig(
					env.getOrDefault(QuestionMode.OPENCODE_CONFIG, System.getenv(QuestionMode.OPENCODE_CONFIG))));
		}
		if (!env.isEmpty()) {
			options.put("env", env);
		}
		return RuntimeOptions.of(options);
	}

}
