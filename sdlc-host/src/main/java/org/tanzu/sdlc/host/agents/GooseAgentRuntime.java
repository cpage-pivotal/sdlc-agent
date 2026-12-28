package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.boot.AcpProperties.PermissionMode;
import org.springaicommunity.acp.harness.config.OnUnsupported;
import org.springaicommunity.acp.harness.goose.GooseRuntime;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;

/**
 * goose, which asks the host before the tools it may not run:
 * <ul>
 * <li>an agent whose requests are refused gets a configuration of the run's own, which
 * lets it load its skills ({@link GoosePermissions}), and may run shell commands that
 * only read the clone ({@link ReadOnlyShell});</li>
 * <li>a question runs in goose's {@code approve} mode, which asks before every tool call,
 * and the host answers by {@link GooseQuestionPermissions}.</li>
 * </ul>
 */
final class GooseAgentRuntime implements AgentRuntime {

	/** goose's modes that ask before a tool that writes. */
	private static final Set<String> ASKING_MODES = Set.of("smart_approve", "approve");

	private static final String QUESTION_MODE = "approve";

	private final AcpHarnessRuntime harness = new GooseRuntime();

	@Override
	public AcpHarnessRuntime harness() {
		return this.harness;
	}

	/** Only when a session that can't have the mode fails: goose's default mode writes. */
	@Override
	public boolean readOnly(AcpProperties template) {
		return template.mode() != null && ASKING_MODES.contains(template.mode())
				&& template.permissions().policy() == PermissionMode.DENY
				&& template.onUnsupported() == OnUnsupported.FAIL;
	}

	@Override
	public boolean asksPermission() {
		return true;
	}

	@Override
	public PermissionPolicy restrictedPermissions(Path workspace) {
		return new ReadOnlyShell(workspace);
	}

	@Override
	public Map<String, String> environment(Map<String, String> env, Path runtimeHome, boolean granted) {
		return granted ? Map.of() : GoosePermissions.write(runtimeHome);
	}

	@Override
	public String questionMode() {
		return QUESTION_MODE;
	}

	@Override
	public PermissionPolicy questionPermissions(Path workspace) {
		return new GooseQuestionPermissions(new ReadOnlyShell(workspace));
	}

	@Override
	public String questionTools(List<String> mcpServers) {
		String shell = "Your shell runs only commands that read your working directory: `git log`, `git show`, "
				+ "`git diff`, `git grep`, `rg`, `cat`, `head`, `tail`, `ls`, `find` and `wc`.";
		return (mcpServers.contains(GooseQuestionPermissions.CLOUD_FOUNDRY))
				? shell + " Of the `cloud-foundry` tools, only these run: "
						+ GooseQuestionPermissions.CLOUD_FOUNDRY_READS.stream()
							.sorted()
							.map(tool -> "`" + tool + "`")
							.collect(Collectors.joining(", "))
						+ ". Look things up with them rather than answer from memory: "
						+ "the environment may have changed. Every other tool is refused."
				: shell + " Every other tool is refused, so don't try it.";
	}

	@Override
	public String skillLoadTitle(String skill) {
		return GooseTitles.skillLoad(skill);
	}

}
