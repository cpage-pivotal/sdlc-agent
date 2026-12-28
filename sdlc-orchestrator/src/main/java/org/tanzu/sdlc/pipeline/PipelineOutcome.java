package org.tanzu.sdlc.pipeline;

import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;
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
 * @param iteration the round of changes the run ended in, 0 for the first (and
 * in a checkpoint from before it was recorded)
 * @param pullRequest the pull request, when one was opened
 * @param comment the approver's comment, if any
 */
public record PipelineOutcome(Result result, Repo repo, String branch, String headSha,
		@JsonSetter(nulls = Nulls.AS_EMPTY) int iteration, @Nullable PullRequest pullRequest, @Nullable String comment) {

	public enum Result {

		PULL_REQUEST_OPENED, REJECTED

	}

}
