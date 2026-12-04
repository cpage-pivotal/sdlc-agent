package org.tanzu.sdlc.pipeline;

import org.tanzu.sdlc.contract.ReviewFeedback;

/**
 * A change and its reviews: the output of the {@code reviews} node.
 */
public record Reviewed(Change change, ReviewVerdict verdict) {

	/**
	 * The coder's next turn, when the reviewers send the change back: the blocking
	 * findings, which are what has to change.
	 */
	public Round sendBack() {
		Round round = this.change.round();
		return new Round(round.plan(),
				new ReviewFeedback(round.iteration() + 1, this.verdict.blockingFindings(), null),
				round.reviewRounds() + 1);
	}

}
