package org.tanzu.sdlc.host.a2a;

import java.util.Optional;

import org.springaicommunity.acp.harness.client.AcpHarnessCapacityException;
import org.springaicommunity.acp.harness.client.AcpHarnessSessionBusyException;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.server.FailureClassifier;
import org.tanzu.sdlc.host.run.RunCapacity;

/**
 * Reasons for the agent client's own failures. The host's code fails a task with a
 * {@code TaskFailedException}, which the executor recognizes by itself.
 */
final class HostFailures implements FailureClassifier {

	/** The failure code of an agent session still busy with an earlier turn. */
	static final String SESSION_BUSY = "session_busy";

	@Override
	public Optional<FailureReason> classify(Throwable failure) {
		for (Throwable t = failure; t != null; t = (t.getCause() != t) ? t.getCause() : null) {
			if (t instanceof AcpHarnessCapacityException) {
				return Optional.of(new FailureReason(RunCapacity.CAPACITY,
						"This host's agent processes are all busy. Try again when a run has finished."));
			}
			if (t instanceof AcpHarnessSessionBusyException) {
				return Optional.of(new FailureReason(SESSION_BUSY,
						"The agent is still working on an earlier request of this run."));
			}
		}
		return Optional.empty();
	}

}
