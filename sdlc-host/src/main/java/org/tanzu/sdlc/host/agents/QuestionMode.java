package org.tanzu.sdlc.host.agents;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import org.jspecify.annotations.Nullable;

import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The session mode a question's fork runs in, which is what holds it to reading only:
 * <ul>
 * <li>goose's {@code approve} asks the host before every tool call, and the host answers
 * by {@link QuestionPermissions};</li>
 * <li>OpenCode asks the host about nothing it was told to allow, and its own {@code plan}
 * mode still runs shell commands that write. So it gets an agent of this host's own, with
 * three tools: read, glob and grep.</li>
 * </ul>
 * A runtime without such a mode can't be asked questions.
 */
final class QuestionMode {

	/** The variable OpenCode reads configuration from last, after the repository's own. */
	static final String OPENCODE_CONFIG = "OPENCODE_CONFIG_CONTENT";

	private static final JsonMapper JSON = JsonMapper.builder().build();

	/**
	 * OpenCode merges agents of the same name, and a repository may configure its own, so
	 * the name is one a repository can't know.
	 */
	private static final String OPENCODE_AGENT = "sdlc-question-" + UUID.randomUUID().toString().substring(0, 8);

	private QuestionMode() {
	}

	/** The mode for a runtime, or null when it has none that only reads. */
	static @Nullable String of(String runtimeId) {
		return switch (runtimeId) {
			case "goose" -> "approve";
			case "opencode" -> OPENCODE_AGENT;
			default -> null;
		};
	}

	/**
	 * OpenCode's inline configuration with the question agent added.
	 * @param configured the configuration the host was deployed with, if any
	 */
	static String openCodeConfig(@Nullable String configured) {
		ObjectNode config = (configured == null || configured.isBlank()) ? JSON.createObjectNode()
				: (ObjectNode) JSON.readTree(configured);
		Map<String, String> permission = new LinkedHashMap<>();
		// OpenCode takes the last rule that matches
		permission.put("*", "deny");
		permission.put("read", "allow");
		permission.put("glob", "allow");
		permission.put("grep", "allow");
		config.withObjectProperty("agent")
			.set(OPENCODE_AGENT, JSON.valueToTree(Map.of("mode", "primary", "description",
					"Answers a question about the work, without changing anything", "permission", permission)));
		return JSON.writeValueAsString(config);
	}

}
