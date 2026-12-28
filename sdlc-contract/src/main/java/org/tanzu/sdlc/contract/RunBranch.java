package org.tanzu.sdlc.contract;

import org.jspecify.annotations.Nullable;

/**
 * The branch of a run, which the coder's host creates.
 */
public final class RunBranch {

	private static final String PREFIX = "sdlc/";

	private RunBranch() {
	}

	/** The branch of the run with the given id. */
	public static String of(String runId) {
		return PREFIX + runId;
	}

	/** Whether a branch is named as a run's are. */
	public static boolean isOne(@Nullable String branch) {
		return branch != null && branch.startsWith(PREFIX);
	}

}
