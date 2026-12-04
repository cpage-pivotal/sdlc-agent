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
 * What the UI reads from GitHub, as the signed-in user: for the new-run page the
 * repository and the open issues a run can start from, and the user themselves (the
 * approver's avatar).
 */
@RestController
@RequestMapping("/api/github")
class GitHubController {

	private final GitHubClient github;

	GitHubController(GitHubClient github) {
		this.github = github;
	}

	@GetMapping("/user")
	GitHubUser user(Authentication authentication) {
		return this.github.user(SignedInUser.of(authentication).id());
	}

	@GetMapping("/repos/{owner}/{name}")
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

	@GetMapping("/repos/{owner}/{name}/issues")
	List<Issue> issues(@PathVariable String owner, @PathVariable String name, Authentication authentication) {
		return this.github.issues(SignedInUser.of(authentication).id(), owner + "/" + name);
	}

}
