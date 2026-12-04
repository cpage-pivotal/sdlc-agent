package org.tanzu.sdlc.pipeline;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.github.PullRequest;

/**
 * How a run ended: the output of the pipeline.
 *
 * @param result a pull request was opened, or the change was rejected
 * @param repo the repository
 * @param branch the run's branch, which stays on GitHub either way
 * @param headSha the last commit of the change
 * @param pullRequest the pull request, when one was opened
 * @param comment the approver's comment, if any
 */
public record PipelineOutcome(Result result, Repo repo, String branch, String headSha,
		@Nullable PullRequest pullRequest, @Nullable String comment) {

	public enum Result {

		PULL_REQUEST_OPENED, REJECTED

	}

}
