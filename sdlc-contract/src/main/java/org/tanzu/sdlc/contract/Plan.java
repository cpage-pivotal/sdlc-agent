package org.tanzu.sdlc.contract;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * What triage decided the run should change: the coder's brief.
 *
 * @param repo the repository to change
 * @param title a short title, which also titles the pull request
 * @param summary what to change and why
 * @param steps the steps triage proposes, in order
 * @param issueUrl the GitHub issue the run started from, absent for a free-text ticket
 */
public record Plan(Repo repo, String title, String summary, List<String> steps, @Nullable String issueUrl) {

	public Plan {
		Contract.requireText(title, "title");
		Contract.requireText(summary, "summary");
		steps = Contract.listOf(steps);
	}

}
