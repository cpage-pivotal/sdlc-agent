package org.tanzu.sdlc.run;

import java.time.Instant;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.pipeline.ApprovalDecision;
import org.tanzu.sdlc.ticket.Ticket;

/**
 * A run's record: who started it, from what, and where it is.
 *
 * @param id the run's id, see {@link org.tanzu.sdlc.pipeline.RunIds}
 * @param owner the id ({@code sub}) of the user who started it: every call of the run is
 * made as them, and only they see and act on it
 * @param repository {@code owner/name}
 * @param branch the run's branch, {@code sdlc/<id>}
 * @param ticket what it started from
 * @param status where it is
 * @param stage the pipeline node it is at or stopped at, absent before the first
 * @param iteration the round of changes the stage works on, 0 for the first
 * @param decision the approver's last decision
 * @param pullRequest the pull request's page, once opened
 * @param deployUrl the dev deployment's URL, while there is one
 * @param failure why it failed, while {@link RunStatus#FAILED} (or discarded after)
 */
public record Run(String id, String owner, String repository, String branch, Ticket ticket, RunStatus status,
		@Nullable String stage, int iteration, @Nullable ApprovalDecision decision, @Nullable String pullRequest,
		@Nullable String deployUrl, @Nullable FailureReason failure, Instant createdAt, Instant updatedAt) {

	/** The prefix of a run's branch, which the coder host creates. */
	public static final String BRANCH_PREFIX = "sdlc/";

	/**
	 * A run that starts now.
	 */
	public static Run started(String id, String owner, Ticket ticket, Instant now) {
		return new Run(id, owner, ticket.repo().fullName(), BRANCH_PREFIX + id, ticket, RunStatus.RUNNING, null, 0,
				null, null, null, null, now, now);
	}

	/**
	 * What the run is about, in a line.
	 */
	@JsonProperty
	public String title() {
		return this.ticket.title();
	}

}
