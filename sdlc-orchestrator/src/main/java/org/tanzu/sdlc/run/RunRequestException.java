package org.tanzu.sdlc.run;

import org.springframework.http.HttpStatus;

/**
 * A request about a run that can't be done: the API answers it as a problem with the
 * given status and {@code code}.
 */
public class RunRequestException extends RuntimeException {

	private final HttpStatus status;

	private final String code;

	public RunRequestException(HttpStatus status, String code, String message) {
		super(message);
		this.status = status;
		this.code = code;
	}

	/**
	 * The run doesn't exist, or isn't the user's.
	 */
	static RunRequestException notFound(String runId) {
		return new RunRequestException(HttpStatus.NOT_FOUND, "run_not_found", "No run " + runId);
	}

	/**
	 * The run isn't in a state that allows the request.
	 */
	public static RunRequestException conflict(String code, String message) {
		return new RunRequestException(HttpStatus.CONFLICT, code, message);
	}

	public HttpStatus status() {
		return this.status;
	}

	public String code() {
		return this.code;
	}

}
