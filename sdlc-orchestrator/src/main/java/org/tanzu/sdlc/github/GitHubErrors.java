package org.tanzu.sdlc.github;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * GitHub's refusals, as the API's problems: a missing repository or issue is a 404, one
 * the user may not see or change a 403, anything else GitHub failed a 502.
 */
@RestControllerAdvice
class GitHubErrors {

	@ExceptionHandler
	ProblemDetail gitHub(GitHubException ex) {
		HttpStatus status = switch (ex.status()) {
			case 404 -> HttpStatus.NOT_FOUND;
			case 401, 403 -> HttpStatus.FORBIDDEN;
			default -> HttpStatus.BAD_GATEWAY;
		};
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, ex.getMessage());
		problem.setProperty("code", "github_" + ex.status());
		return problem;
	}

}
