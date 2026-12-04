package org.tanzu.sdlc.github;

/**
 * An open pull request.
 *
 * @param state {@code open} or {@code closed}
 * @param created whether this call opened it; false when it was open already (a run's
 * step that is replayed opens no second one)
 */
public record PullRequest(int number, String htmlUrl, String state, boolean draft, boolean created) {

}
