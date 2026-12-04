package org.tanzu.sdlc.pipeline;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.ReviewFeedback;

/**
 * A turn of the coder: the input of the {@code implement} node.
 *
 * @param plan the run's plan, sent on every turn (a coder session lost to a host restart
 * starts again from it)
 * @param feedback what to change this time, absent on the first turn
 * @param reviewRounds how many times the reviewers have sent the change back so far; the
 * pipeline stops looping at {@code sdlc.pipeline.max-review-rounds}
 */
public record Round(Plan plan, @Nullable ReviewFeedback feedback, int reviewRounds) {

	/**
	 * The first turn of a run.
	 */
	public static Round first(Plan plan) {
		return new Round(plan, null, 0);
	}

	/**
	 * Which round of changes this is: 0 for the first turn, then the feedback's.
	 */
	public int iteration() {
		ReviewFeedback feedback = this.feedback;
		return (feedback != null) ? feedback.iteration() : 0;
	}

	/**
	 * What the coder host is sent.
	 */
	public ImplementRequest request() {
		return new ImplementRequest(this.plan, this.feedback);
	}

}
