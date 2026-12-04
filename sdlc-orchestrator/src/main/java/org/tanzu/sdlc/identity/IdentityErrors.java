package org.tanzu.sdlc.identity;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * The API's answers when the user's identity can't be used: each a problem with a
 * {@code code} the UI acts on, and where to go next.
 */
@RestControllerAdvice
class IdentityErrors {

	@ExceptionHandler
	ProblemDetail signInRequired(SignInRequiredException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.UNAUTHORIZED, ex.getMessage());
		problem.setProperty("code", SignInRequiredException.CODE);
		problem.setProperty("loginUrl", IdentityConfiguration.LOGIN_PATH);
		return problem;
	}

	@ExceptionHandler
	ProblemDetail grantRequired(GrantRequiredException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.FORBIDDEN, ex.getMessage());
		problem.setProperty("code", GrantRequiredException.CODE);
		problem.setProperty("systems", ex.systems());
		problem.setProperty("grantUrl", ex.grantUrl());
		return problem;
	}

	@ExceptionHandler
	ProblemDetail brokerUnavailable(BrokerUnavailableException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, ex.getMessage());
		problem.setProperty("code", BrokerUnavailableException.CODE);
		return problem;
	}

}
