package org.tanzu.sdlc.run;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.github.Comparison;
import org.tanzu.sdlc.github.GitHubClient;
import org.tanzu.sdlc.github.GitHubNames;
import org.tanzu.sdlc.github.Repository;
import org.tanzu.sdlc.identity.GrantCheck;
import org.tanzu.sdlc.identity.Grants;
import org.tanzu.sdlc.identity.SignedInUser;
import org.tanzu.sdlc.pipeline.ApprovalDecision;
import org.tanzu.sdlc.pipeline.ApprovalPacket;
import org.tanzu.sdlc.pipeline.Failures;
import org.tanzu.sdlc.pipeline.PipelineRunner;
import org.tanzu.sdlc.pipeline.RunActiveException;
import org.tanzu.sdlc.pipeline.RunIds;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.http.HttpStatus;

/**
 * What a user does with their runs: start one, decide on its change, cancel, retry or
 * discard it, and read it. A run is its owner's alone: anyone else is told it doesn't
 * exist.
 *
 * <p>
 * A run's record says it is {@link RunStatus#RUNNING} before the runner starts it, since
 * the runner's thread records how it goes from its first event on; if the runner refuses,
 * the record is put back as it was.
 */
public class Runs {

	/** A run that was executing when the orchestrator stopped. */
	public static final String INTERRUPTED = "interrupted";

	private static final Log logger = LogFactory.getLog(Runs.class);

	private final RunRepository repository;

	private final RunEvents events;

	private final PipelineRunner runner;

	private final GrantCheck grants;

	private final GitHubClient github;

	private final Clock clock;

	private final int listLimit;

	public Runs(RunRepository repository, RunEvents events, PipelineRunner runner, GrantCheck grants,
			GitHubClient github, Clock clock, int listLimit) {
		this.repository = repository;
		this.events = events;
		this.runner = runner;
		this.grants = grants;
		this.github = github;
		this.clock = clock;
		this.listLimit = listLimit;
	}

	/**
	 * Starts a run, once the user has granted what it needs and may push to the
	 * repository.
	 * @throws org.tanzu.sdlc.identity.GrantRequiredException if a system isn't granted
	 * @throws org.tanzu.sdlc.github.GitHubException if GitHub refuses the repository or
	 * the issue
	 */
	public Run start(SignedInUser user, NewRun request) {
		request.validate();
		Grants granted = this.grants.status(user.id());
		if (!granted.ready()) {
			// throws, naming every system missing
			this.grants.require(user.id());
		}
		Repository repository = this.github.repository(user.id(), request.repository());
		// Anonymous (no broker): GitHub doesn't say, and the hosts' pushes will tell
		if (granted.brokerConfigured() && !repository.canPush()) {
			throw new RunRequestException(HttpStatus.FORBIDDEN, "push_required",
					"You can't push to " + repository.fullName() + ", where a run pushes its branch");
		}
		String baseBranch = request.baseBranch();
		Repo repo = repository
			.repo((baseBranch != null && !baseBranch.isBlank()) ? GitHubNames.ref(baseBranch.strip())
					: repository.defaultBranch());
		Integer issue = request.issue();
		Ticket ticket = (issue != null) ? Ticket.of(repo, this.github.issue(user.id(), repository.fullName(), issue))
				: Ticket.freeText(repo, Objects.requireNonNull(request.text()));

		Run run = Run.started(RunIds.next(), user.id(), ticket, Instant.now(this.clock));
		this.repository.insert(run);
		publishStatus(run.id());
		try {
			this.runner.start(run.id(), user.id(), ticket);
		}
		catch (RuntimeException ex) {
			this.repository.status(run.id(), RunStatus.FAILED, Failures.reason(ex));
			publishStatus(run.id());
			throw ex;
		}
		return get(user, run.id());
	}

	/**
	 * Resumes a run stopped for approval with its owner's decision.
	 */
	public Run decide(SignedInUser user, String runId, ApprovalDecision decision) {
		Run run = get(user, runId);
		if (run.status() != RunStatus.AWAITING_APPROVAL) {
			throw RunRequestException.conflict("not_awaiting_approval",
					"Run " + runId + " is not waiting for a decision (" + run.status() + ")");
		}
		this.repository.decided(runId, decision);
		this.events.publish(runId, new RunActivity.Decision(decision.kind(), decision.comment()));
		publishStatus(runId);
		try {
			this.runner.resume(runId, run.owner(), decision);
		}
		catch (IllegalStateException ex) {
			// no checkpoint to resume from, or executing already
			restore(run);
			throw (ex instanceof RunActiveException) ? ex
					: RunRequestException.conflict("not_resumable", ex.getMessage());
		}
		catch (RuntimeException ex) {
			restore(run);
			throw ex;
		}
		return get(user, runId);
	}

	/**
	 * Cancels a run that is executing: its hosts are told to stop, and it can be retried
	 * later.
	 */
	public Run cancel(SignedInUser user, String runId) {
		get(user, runId);
		if (!this.runner.isExecuting(runId)) {
			throw RunRequestException.conflict("not_running", "Run " + runId + " is not executing");
		}
		if (this.runner.cancel(runId).isEmpty()) {
			logger.warn("Run " + runId + " did not stop in time after its cancel");
		}
		return get(user, runId);
	}

	/**
	 * Runs a failed or cancelled run again from its last checkpoint.
	 */
	public Run retry(SignedInUser user, String runId) {
		Run run = get(user, runId);
		if (!run.status().canRetry()) {
			throw RunRequestException.conflict("not_retryable",
					"Only a failed or cancelled run can be retried; run " + runId + " is " + run.status());
		}
		this.grants.require(user.id());
		this.repository.status(runId, RunStatus.RUNNING, null);
		publishStatus(runId);
		try {
			this.runner.retry(runId, run.owner(), run.ticket());
		}
		catch (RuntimeException ex) {
			restore(run);
			throw ex;
		}
		return get(user, runId);
	}

	/**
	 * Ends a run that is not executing for good: the hosts release it (the dev app is
	 * deleted) and its checkpoint is deleted.
	 */
	public Run discard(SignedInUser user, String runId) {
		Run run = get(user, runId);
		if (!run.status().canDiscard()) {
			throw RunRequestException.conflict("not_discardable",
					"Run " + runId + " is " + run.status() + ": nothing to discard");
		}
		this.runner.discard(runId, run.owner(), run.ticket().repo().name());
		this.repository.status(runId, RunStatus.DISCARDED, run.failure());
		this.repository.deployUrl(runId, null);
		publishStatus(runId);
		return get(user, runId);
	}

	/**
	 * One of the user's runs.
	 */
	public Run get(SignedInUser user, String runId) {
		return this.repository.find(runId)
			.filter(run -> run.owner().equals(user.id()))
			.orElseThrow(() -> RunRequestException.notFound(runId));
	}

	/**
	 * The user's runs, the most recent first.
	 */
	public List<Run> list(SignedInUser user) {
		return this.repository.findByOwner(user.id(), this.listLimit);
	}

	/**
	 * What the approver decides on.
	 */
	public ApprovalView approval(SignedInUser user, String runId) {
		Run run = get(user, runId);
		if (run.status() != RunStatus.AWAITING_APPROVAL) {
			throw RunRequestException.conflict("not_awaiting_approval",
					"Run " + runId + " is not waiting for a decision (" + run.status() + ")");
		}
		return this.repository.approval(runId)
			.map(ApprovalView::of)
			.orElseThrow(() -> RunRequestException.conflict("not_awaiting_approval", "Run " + runId + " has no change"));
	}

	/**
	 * What the run's branch changes against its base, as the user: while it waits for
	 * approval, the commit up for approval.
	 */
	public Comparison diff(SignedInUser user, String runId) {
		Run run = get(user, runId);
		String head = (run.status() == RunStatus.AWAITING_APPROVAL)
				? this.repository.approval(runId).map(ApprovalPacket::change).map(ChangeSummary::headSha).orElse(run.branch())
				: run.branch();
		return this.github.compare(user.id(), run.repository(), run.ticket().repo().baseBranch(), head);
	}

	/**
	 * Fails the runs recorded as executing that are not: the orchestrator stopped while
	 * they were. Each can be retried from its last checkpoint.
	 * @return how many were
	 */
	public int failInterrupted() {
		List<String> running = this.repository.findRunning()
			.stream()
			.filter(runId -> !this.runner.isExecuting(runId))
			.toList();
		FailureReason reason = new FailureReason(INTERRUPTED,
				"The orchestrator restarted while the run was executing; retry it to go on from its last checkpoint");
		for (String runId : running) {
			this.repository.status(runId, RunStatus.FAILED, reason);
			this.repository.find(runId).ifPresent(run -> this.events.publish(runId,
					new RunActivity.Alert(RunActivity.AlertKind.FAILED, Actor.PIPELINE, reason.message(),
							RunEventMapper.details("code", reason.code(), "stage", run.stage()))));
			publishStatus(runId);
		}
		return running.size();
	}

	private void restore(Run run) {
		this.repository.restore(run);
		publishStatus(run.id());
	}

	private void publishStatus(String runId) {
		this.repository.find(runId).ifPresent(run -> this.events.publish(runId, RunActivity.Status.of(run)));
	}

}
