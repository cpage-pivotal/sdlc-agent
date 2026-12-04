package org.tanzu.sdlc.run;

import org.tanzu.sdlc.pipeline.RunActiveException;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The runs API's refusals as problems, each with a {@code code} the UI acts on. The
 * user's identity and GitHub's refusals have their own ({@code IdentityErrors},
 * {@code GitHubErrors}).
 */
@RestControllerAdvice(assignableTypes = { RunController.class, RunStreamController.class })
class RunErrors {

	@ExceptionHandler
	ProblemDetail refused(RunRequestException ex) {
		return problem(ex.status(), ex.code(), ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail active(RunActiveException ex) {
		return problem(HttpStatus.CONFLICT, "run_active", ex.getMessage());
	}

	@ExceptionHandler
	ProblemDetail invalid(IllegalArgumentException ex) {
		return problem(HttpStatus.BAD_REQUEST, "invalid_request", ex.getMessage());
	}

	private static ProblemDetail problem(HttpStatus status, String code, String message) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, message);
		problem.setProperty("code", code);
		return problem;
	}

}
