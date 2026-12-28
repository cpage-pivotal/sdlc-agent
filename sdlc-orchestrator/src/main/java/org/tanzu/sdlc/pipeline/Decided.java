package org.tanzu.sdlc.pipeline;

import java.util.List;

import org.tanzu.sdlc.contract.ReviewFeedback;

/**
 * A candidate and the approver's decision: the output of the {@code approve} node.
 */
public record Decided(Candidate candidate, ApprovalDecision decision) {

	public boolean is(ApprovalDecision.Kind kind) {
		return this.decision.kind() == kind;
	}

	public Change change() {
		return this.candidate.reviewed().change();
	}

	/**
	 * The coder's next turn, when the approver asked for changes: their comment alone.
	 * The reviews that follow count against no limit of their own.
	 */
	public Round changesRequested() {
		Round round = change().round();
		return new Round(round.plan(), new ReviewFeedback(round.iteration() + 1, List.of(), this.decision.comment()),
				round.reviewRounds());
	}

	/**
	 * How the run ends when the change was rejected.
	 */
	public PipelineOutcome rejected() {
		Change change = change();
		return new PipelineOutcome(PipelineOutcome.Result.REJECTED, change.plan().repo(), change.summary().branch(),
				change.summary().headSha(), change.round().iteration(), null, this.decision.comment());
	}

}
