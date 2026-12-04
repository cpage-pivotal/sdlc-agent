package org.tanzu.sdlc.run;

import java.net.URI;
import java.util.List;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.github.Comparison;
import org.tanzu.sdlc.identity.SignedInUser;
import org.tanzu.sdlc.pipeline.ApprovalDecision;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * The signed-in user's runs: start one, follow it ({@link RunStreamController}), decide
 * on its change, cancel, retry or discard it.
 *
 * <pre>
 * POST   /api/runs                   {repository, baseBranch?, issue? | text?} → 201 Run
 * GET    /api/runs                   the user's runs, the most recent first
 * GET    /api/runs/{id}              one run
 * GET    /api/runs/{id}/approval     what the approver decides on (409 unless waiting)
 * GET    /api/runs/{id}/diff         the change against its base, from GitHub
 * POST   /api/runs/{id}/decision     {kind: APPROVED | CHANGES_REQUESTED | REJECTED, comment?}
 * POST   /api/runs/{id}/cancel       stops a run that is executing
 * POST   /api/runs/{id}/retry        goes on from the last checkpoint of a failed or cancelled run
 * DELETE /api/runs/{id}              ends a run that is not executing, for good
 * </pre>
 */
@RestController
@RequestMapping("/api/runs")
class RunController {

	private final Runs runs;

	RunController(Runs runs) {
		this.runs = runs;
	}

	@PostMapping
	ResponseEntity<Run> start(@RequestBody NewRun request, Authentication authentication) {
		Run run = this.runs.start(SignedInUser.of(authentication), request);
		return ResponseEntity.created(URI.create("/api/runs/" + run.id())).body(run);
	}

	@GetMapping
	List<Run> list(Authentication authentication) {
		return this.runs.list(SignedInUser.of(authentication));
	}

	@GetMapping("/{id}")
	Run get(@PathVariable String id, Authentication authentication) {
		return this.runs.get(SignedInUser.of(authentication), id);
	}

	@GetMapping("/{id}/approval")
	ApprovalView approval(@PathVariable String id, Authentication authentication) {
		return this.runs.approval(SignedInUser.of(authentication), id);
	}

	@GetMapping("/{id}/diff")
	Comparison diff(@PathVariable String id, Authentication authentication) {
		return this.runs.diff(SignedInUser.of(authentication), id);
	}

	@PostMapping("/{id}/decision")
	Run decide(@PathVariable String id, @RequestBody DecisionRequest request, Authentication authentication) {
		return this.runs.decide(SignedInUser.of(authentication), id, request.decision());
	}

	@PostMapping("/{id}/cancel")
	Run cancel(@PathVariable String id, Authentication authentication) {
		return this.runs.cancel(SignedInUser.of(authentication), id);
	}

	@PostMapping("/{id}/retry")
	Run retry(@PathVariable String id, Authentication authentication) {
		return this.runs.retry(SignedInUser.of(authentication), id);
	}

	@DeleteMapping("/{id}")
	Run discard(@PathVariable String id, Authentication authentication) {
		return this.runs.discard(SignedInUser.of(authentication), id);
	}

	/**
	 * The approver's decision as sent: checked here, so that a bad one is answered as
	 * {@code invalid_request}.
	 */
	record DecisionRequest(ApprovalDecision.@Nullable Kind kind, @Nullable String comment) {

		ApprovalDecision decision() {
			if (this.kind == null) {
				throw new IllegalArgumentException("Decide: APPROVED, CHANGES_REQUESTED or REJECTED");
			}
			return new ApprovalDecision(this.kind, this.comment);
		}

	}

}
