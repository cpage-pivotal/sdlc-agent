package org.tanzu.agent.a2a.server;

import java.util.Optional;

import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.failure.TaskFailedException;

/**
 * Gives the failure of a run a reason its caller can act on, e.g. maps a missing
 * delegation to {@code user_delegation_required}. A failure no classifier recognizes
 * fails the task as {@link FailureReason#INTERNAL}, without the exception's message,
 * which may hold details the caller shouldn't see.
 */
@FunctionalInterface
public interface FailureClassifier {

	/**
	 * The reason for the given failure, or empty if this classifier doesn't recognize it.
	 */
	Optional<FailureReason> classify(Throwable failure);

	/**
	 * Recognizes a {@link TaskFailedException} anywhere in the cause chain.
	 */
	static FailureClassifier taskFailedException() {
		return failure -> {
			for (Throwable t = failure; t != null; t = (t.getCause() != t) ? t.getCause() : null) {
				if (t instanceof TaskFailedException tfe) {
					return Optional.of(tfe.reason());
				}
			}
			return Optional.empty();
		};
	}

}
