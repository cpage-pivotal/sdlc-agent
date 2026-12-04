package org.tanzu.sdlc.ticket;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.github.Issue;

/**
 * What a run starts from: a GitHub issue, or a few lines of free text, against one
 * repository. Triage turns it into the run's plan.
 *
 * @param repo the repository to change, and the branch to start from
 * @param title what the ticket is about, in a line
 * @param text the ticket's description: the issue's body, or the free text; may be empty
 * for an issue with no body
 * @param issueUrl the issue's page, absent for a free-text ticket; the pull request
 * closes it
 */
public record Ticket(Repo repo, String title, String text, @Nullable String issueUrl) {

	/** The longest title a free-text ticket gets from its first line. */
	public static final int TITLE_LENGTH = 80;

	public Ticket {
		if (title == null || title.isBlank()) {
			throw new IllegalArgumentException("A ticket needs a title");
		}
		title = title.strip();
		text = (text != null) ? text.strip() : "";
	}

	/**
	 * A ticket from a GitHub issue.
	 */
	public static Ticket of(Repo repo, Issue issue) {
		return new Ticket(repo, issue.title(), issue.body(), issue.htmlUrl());
	}

	/**
	 * A ticket from free text, titled by its first line.
	 */
	public static Ticket freeText(Repo repo, String text) {
		if (text == null || text.isBlank()) {
			throw new IllegalArgumentException("Describe the change");
		}
		String stripped = text.strip();
		String firstLine = stripped.lines().findFirst().orElse(stripped).strip();
		String title = (firstLine.length() > TITLE_LENGTH) ? firstLine.substring(0, TITLE_LENGTH - 1).strip() + "…"
				: firstLine;
		return new Ticket(repo, title, stripped, null);
	}

	/**
	 * Whether the ticket is a GitHub issue.
	 */
	public boolean fromIssue() {
		return this.issueUrl != null;
	}

}
