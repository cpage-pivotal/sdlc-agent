package org.tanzu.sdlc.host.agents;

import java.util.List;
import java.util.Locale;
import java.util.Set;

import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.Severity;
import org.tanzu.sdlc.host.workspace.RunWorkspace.Diff;

/**
 * The files of a repository that coding agents read as instructions, not as code: its
 * skills, and its {@code AGENTS.md} and the like.
 *
 * <p>
 * A reviewer works in a clone of the commit it reviews, so its agent reads that commit's
 * instruction files too. A change that adds or edits one could steer the review of
 * itself, whether the coder was led to write it by the issue it worked from or not. So the
 * host, not the reviewer, reports every such file the change touches, as a security
 * finding the approver sees: it doesn't block, because a plan may mean to change them, but
 * no reviewer's answer can leave it out.
 */
final class AgentInstructionFiles {

	/** The rule the host's finding cites. */
	static final String RULE = "SDLC-AGENT-001";

	/** Directories whose contents agents read as their configuration or skills. */
	private static final Set<String> DIRECTORIES = Set.of(".agents", ".goose", ".claude", ".codex", ".opencode",
			".cursor", ".github/instructions");

	/** Files agents read as instructions, in whatever directory they are. */
	private static final Set<String> FILES = Set.of("agents.md", "claude.md", "gemini.md", ".goosehints",
			".cursorrules", "copilot-instructions.md");

	private AgentInstructionFiles() {
	}

	/**
	 * Whether agents read the file at this path, from the repository root, as
	 * instructions.
	 */
	static boolean matches(String path) {
		String normalized = path.replace('\\', '/');
		String name = normalized.substring(normalized.lastIndexOf('/') + 1).toLowerCase(Locale.ROOT);
		if (FILES.contains(name)) {
			return true;
		}
		String withSlashes = "/" + normalized + "/";
		return DIRECTORIES.stream().anyMatch(directory -> withSlashes.contains("/" + directory + "/"));
	}

	/**
	 * The host's findings for a change: one for each instruction file it touches.
	 */
	static List<Finding> findings(Diff change) {
		return change.files()
			.stream()
			.filter(file -> matches(file.path()))
			.map(file -> new Finding(ReviewKind.SECURITY, Severity.MEDIUM, RULE, file.path(), null,
					"Changes instructions that coding agents read (" + file.change() + ")",
					"Agents, the reviewers of this change among them, read this file as instructions rather than "
							+ "as code, so it can change what they do. Check that the plan asked for it and that "
							+ "it tells agents nothing they shouldn't do. The reviewers' findings on this change "
							+ "may reflect it."))
			.toList();
	}

}
