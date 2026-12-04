package org.tanzu.sdlc.contract;

import java.util.List;

/**
 * What a coder turn left on the run's branch, pushed.
 *
 * @param branch the run's branch, {@code sdlc/<runId>}
 * @param headSha the commit the branch points at
 * @param files the paths the branch changes, relative to the repository root, against
 * the base branch
 * @param summary what the coder says it did
 */
public record ChangeSummary(String branch, String headSha, List<String> files, String summary) {

	public ChangeSummary {
		Contract.requireText(branch, "branch");
		Contract.requireText(headSha, "headSha");
		files = Contract.listOf(files);
		summary = (summary != null) ? summary : "";
	}

}
