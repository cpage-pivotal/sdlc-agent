package org.tanzu.sdlc.contract;

/**
 * What a host serves besides A2A, as URI templates.
 */
public final class HostPaths {

	/** A run on the host, which the orchestrator releases with DELETE. */
	public static final String RUN = "/runs/{runId}";

	/** The questions to a run's agents: POST an {@link AgentQuestion}, for its {@link AgentAnswer}. */
	public static final String QUESTIONS = RUN + "/questions";

	/** A question being answered, which DELETE stops. */
	public static final String QUESTION = QUESTIONS + "/{questionId}";

	private HostPaths() {
	}

}
