package org.tanzu.sdlc.github;

import java.net.URI;
import java.util.Optional;

/**
 * An issue, by repository and number: what a pull request names to close it.
 *
 * @param repository {@code owner/name}
 */
public record IssueRef(String repository, int number) {

	public IssueRef {
		GitHubNames.repository(repository);
		if (number < 1) {
			throw new IllegalArgumentException("An issue number is positive");
		}
	}

	static IssueRef of(Issue issue) {
		return new IssueRef(issue.repository(), issue.number());
	}

	/**
	 * The issue an issue page's URL names ({@code https://github.com/owner/name/issues/12}),
	 * if it names one.
	 */
	public static Optional<IssueRef> parse(String htmlUrl) {
		try {
			String[] segments = URI.create(htmlUrl).getPath().split("/");
			// "", owner, name, "issues", number
			if (segments.length == 5 && "issues".equals(segments[3])) {
				return Optional.of(new IssueRef(segments[1] + "/" + segments[2], Integer.parseInt(segments[4])));
			}
		}
		catch (RuntimeException ex) {
			// not an issue's URL
		}
		return Optional.empty();
	}

	/**
	 * The keyword that closes this issue when a pull request in {@code repository} merges:
	 * {@code Closes #12} in the same repository, {@code Closes owner/name#12} in another.
	 */
	public String closingReference(String repository) {
		return "Closes " + (this.repository.equalsIgnoreCase(repository) ? "" : this.repository) + "#" + this.number;
	}

}
