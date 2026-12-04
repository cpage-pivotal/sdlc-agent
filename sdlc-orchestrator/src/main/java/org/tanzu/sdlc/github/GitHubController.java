package org.tanzu.sdlc.github;

import java.util.List;

import org.tanzu.sdlc.identity.SignedInUser;

import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * What the UI's new-run page reads from GitHub, as the signed-in user: the repository,
 * and the open issues a run can start from.
 */
@RestController
@RequestMapping("/api/github/repos/{owner}/{name}")
class GitHubController {

	private final GitHubClient github;

	GitHubController(GitHubClient github) {
		this.github = github;
	}

	@GetMapping
	Repository repository(@PathVariable String owner, @PathVariable String name, Authentication authentication) {
		return this.github.repository(SignedInUser.of(authentication).id(), owner + "/" + name);
	}

	/**
	 * A repository name GitHub can't have.
	 */
	@ExceptionHandler
	ProblemDetail invalidName(IllegalArgumentException ex) {
		ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, ex.getMessage());
		problem.setProperty("code", "invalid_request");
		return problem;
	}

	@GetMapping("/issues")
	List<Issue> issues(@PathVariable String owner, @PathVariable String name, Authentication authentication) {
		return this.github.issues(SignedInUser.of(authentication).id(), owner + "/" + name);
	}

}
