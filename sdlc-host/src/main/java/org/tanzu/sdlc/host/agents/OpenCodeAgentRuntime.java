package org.tanzu.sdlc.host.agents;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.opencode.OpenCodeRuntime;
import org.springaicommunity.acp.harness.permission.PermissionPolicy;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * OpenCode, which asks the host about nothing it was told to allow, and whose own
 * {@code plan} mode still runs shell commands that write. So no mode of it is known to
 * only read, and a question runs as an agent of this host's own, added to its
 * configuration, with three tools: read, glob and grep.
 */
final class OpenCodeAgentRuntime implements AgentRuntime {

	/** The variable OpenCode reads configuration from last, after the repository's own. */
	static final String CONFIG = "OPENCODE_CONFIG_CONTENT";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	private final AcpHarnessRuntime harness = new OpenCodeRuntime();

	/**
	 * OpenCode merges agents of the same name, and a repository may configure its own, so
	 * the name is one a repository can't know.
	 */
	private final String questionAgent = "sdlc-question-" + UUID.randomUUID().toString().substring(0, 8);

	@Override
	public AcpHarnessRuntime harness() {
		return this.harness;
	}

	@Override
	public boolean readOnly(AcpProperties template) {
		return false;
	}

	@Override
	public boolean asksPermission() {
		return false;
	}

	@Override
	public PermissionPolicy restrictedPermissions(Path workspace) {
		return PermissionPolicy.deny();
	}

	@Override
	public Map<String, String> environment(Map<String, String> env, Path runtimeHome, boolean granted) {
		return Map.of(CONFIG, withQuestionAgent(env.getOrDefault(CONFIG, System.getenv(CONFIG))));
	}

	@Override
	public String questionMode() {
		return this.questionAgent;
	}

	/** The question's agent has its tools without asking, and may have no other. */
	@Override
	public PermissionPolicy questionPermissions(Path workspace) {
		return PermissionPolicy.deny();
	}

	@Override
	public String questionTools(List<String> mcpServers) {
		return "You have three tools here: read, glob and grep.";
	}

	@Override
	public @Nullable String skillLoadTitle(String skill) {
		return null;
	}

	/**
	 * OpenCode's inline configuration with the question agent added.
	 * @param configured the configuration the host was deployed with, if any
	 */
	String withQuestionAgent(@Nullable String configured) {
		ObjectNode config = (configured == null || configured.isBlank()) ? JSON.createObjectNode()
				: (ObjectNode) JSON.readTree(configured);
		Map<String, String> permission = new LinkedHashMap<>();
		// OpenCode takes the last rule that matches
		permission.put("*", "deny");
		permission.put("read", "allow");
		permission.put("glob", "allow");
		permission.put("grep", "allow");
		config.withObjectProperty("agent")
			.set(this.questionAgent, JSON.valueToTree(Map.of("mode", "primary", "description",
					"Answers a question about the work, without changing anything", "permission", permission)));
		return JSON.writeValueAsString(config);
	}

}
