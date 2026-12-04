package org.tanzu.sdlc.pipeline;

import org.tanzu.sdlc.github.PullRequest;
import org.tanzu.sdlc.github.PullRequestDraft;

/**
 * Opens a run's pull request, as the user: GitHub's, in the application.
 */
@FunctionalInterface
public interface PullRequests {

	/**
	 * Opens the pull request, or answers the one already open for the same branches.
	 */
	PullRequest open(String userId, PullRequestDraft draft);

}
