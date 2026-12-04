package org.tanzu.sdlc.pipeline;

/**
 * The run is executing already: it can't be started, resumed or retried again, or
 * discarded, until it stops.
 */
public class RunActiveException extends IllegalStateException {

	public RunActiveException(String runId) {
		super("Run " + runId + " is running");
	}

}
