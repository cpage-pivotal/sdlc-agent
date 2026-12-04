package org.tanzu.sdlc.github;

/**
 * A pull request to open.
 *
 * @param repository {@code owner/name}
 * @param head the branch with the change, in the same repository
 * @param base the branch it merges into
 * @param body markdown: what changed, the run, its reviews, the issue it closes
 * @param draft open it as a draft
 */
public record PullRequestDraft(String repository, String head, String base, String title, String body,
		boolean draft) {

	public PullRequestDraft {
		GitHubNames.repository(repository);
		GitHubNames.ref(head);
		GitHubNames.ref(base);
		if (title == null || title.isBlank()) {
			throw new IllegalArgumentException("A pull request needs a title");
		}
		body = (body != null) ? body : "";
	}

}
