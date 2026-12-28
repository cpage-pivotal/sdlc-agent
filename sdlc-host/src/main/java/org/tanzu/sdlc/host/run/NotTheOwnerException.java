package org.tanzu.sdlc.host.run;

import org.tanzu.agent.a2a.failure.TaskFailedException;

/**
 * The run belongs to another user, who opened it. An A2A task fails with it as
 * {@value #CODE}; a REST call is answered 403 ({@link RunErrors}).
 */
public class NotTheOwnerException extends TaskFailedException {

	/** The failure code. */
	public static final String CODE = "run_owned_by_another_user";

	NotTheOwnerException(String runId) {
		super(CODE, "Run " + runId + " belongs to another user.");
	}

}
