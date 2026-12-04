package org.tanzu.sdlc.github;

import java.time.Instant;
import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * An open issue a run can start from.
 *
 * @param repository the repository it belongs to, {@code owner/name}
 * @param body its description, empty if it has none
 * @param author the login of whoever opened it
 */
public record Issue(String repository, int number, String title, String body, String htmlUrl, String author,
		List<String> labels, @Nullable Instant updatedAt) {

	public Issue {
		labels = List.copyOf(labels);
	}

	/**
	 * How a pull request in {@code repository} closes this issue when it merges.
	 */
	public String closingReference(String repository) {
		return IssueRef.of(this).closingReference(repository);
	}

}
