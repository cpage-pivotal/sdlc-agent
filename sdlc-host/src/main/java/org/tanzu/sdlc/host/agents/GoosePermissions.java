package org.tanzu.sdlc.host.agents;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * A goose configuration directory of the run's own, holding the tools goose may always
 * run: for a goose that asks before the rest ({@code smart_approve}), whose requests the
 * host refuses.
 *
 * <p>
 * In {@code smart_approve}, goose runs a tool annotated read-only, and asks the session's
 * model whether a call of any other tool is read-only. Its own {@code load_skill} has no
 * annotation, so whether a reviewer could read its rules was up to the model: a model
 * that judged a skill load not read-only had the load refused. goose also records each
 * tool judged not read-only in its {@code permission.yaml}, and asks before every later
 * call of it without judging again: in a shared configuration directory, one wrong
 * judgment refused the tool to every later run. A tool the file allows always is never
 * judged.
 *
 * <p>
 * goose reads its configuration directory from {@code $XDG_CONFIG_HOME/goose} on Linux.
 * Everything else it needs comes from its environment (provider, model, key), so the
 * directory holds nothing else; its sessions and logs stay where they were.
 */
final class GoosePermissions {

	/** The variable goose finds its configuration directory under. */
	static final String CONFIG_HOME = "XDG_CONFIG_HOME";

	/** goose's tool that loads a skill, or one of the skill's files. */
	static final String LOAD_SKILL = "load_skill";

	/** The tools goose always runs: loading the skills the host installed. */
	static final List<String> ALWAYS_ALLOW = List.of(LOAD_SKILL);

	private GoosePermissions() {
	}

	/**
	 * Writes the run's goose configuration under its runtime home.
	 * @return the environment that points goose at it
	 */
	static Map<String, String> write(Path runtimeHome) {
		Path configHome = runtimeHome.resolve("config").toAbsolutePath();
		try {
			Path goose = Files.createDirectories(configHome.resolve("goose"));
			Files.writeString(goose.resolve("permission.yaml"), yaml(ALWAYS_ALLOW));
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not write goose's permissions under " + configHome, ex);
		}
		return Map.of(CONFIG_HOME, configHome.toString());
	}

	/**
	 * goose's {@code permission.yaml}: the user's own decisions, each list present, since
	 * goose requires all three.
	 */
	static String yaml(List<String> alwaysAllow) {
		StringBuilder yaml = new StringBuilder("user:\n  always_allow:\n");
		alwaysAllow.forEach(tool -> yaml.append("  - ").append(tool).append('\n'));
		return yaml.append("  ask_before: []\n  never_allow: []\n").toString();
	}

}
