package org.tanzu.sdlc.contract;

import org.jspecify.annotations.Nullable;

/**
 * A turn of the coder. The plan always travels, with the feedback once there is some: a
 * coder session that lives on has heard the plan and is sent only the feedback, but one
 * that was lost (a host restart) starts again from both.
 *
 * @param plan the run's plan
 * @param feedback what to change this time, absent on the first turn
 */
public record ImplementRequest(Plan plan, @Nullable ReviewFeedback feedback) {

	/**
	 * The first turn of a run.
	 */
	public static ImplementRequest of(Plan plan) {
		return new ImplementRequest(plan, null);
	}

}
