package org.tanzu.agent.a2a.failure;

import org.jspecify.annotations.Nullable;

/**
 * Thrown by an agent to fail its A2A task with a reason the caller can act on. The
 * server finds it anywhere in the cause chain of the run's failure.
 */
public class TaskFailedException extends RuntimeException {

	private final FailureReason reason;

	public TaskFailedException(String code, String message) {
		this(new FailureReason(code, message), null);
	}

	public TaskFailedException(FailureReason reason, @Nullable Throwable cause) {
		super(reason.text(), cause);
		this.reason = reason;
	}

	public FailureReason reason() {
		return this.reason;
	}

}
