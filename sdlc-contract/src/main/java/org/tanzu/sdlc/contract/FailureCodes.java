package org.tanzu.sdlc.contract;

/**
 * The codes of the failures that both a host and the orchestrator can report: the UI acts
 * on the code, wherever it came from.
 */
public final class FailureCodes {

	/** The user hasn't granted a system to the credential broker yet. */
	public static final String USER_DELEGATION_REQUIRED = "user_delegation_required";

	/** The credential broker failed to answer. */
	public static final String BROKER_UNAVAILABLE = "broker_unavailable";

	private FailureCodes() {
	}

}
