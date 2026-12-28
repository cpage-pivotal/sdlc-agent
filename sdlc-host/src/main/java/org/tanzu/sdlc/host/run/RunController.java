package org.tanzu.sdlc.host.run;

import java.util.List;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.contract.HostPaths;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.host.identity.RunUser;

import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The orchestrator's cleanup of a run, after its pull request was opened or the change
 * rejected, with the user's bearer: the role's cleanup (the deployer deletes the dev
 * app), then the run's agents, files and delegations.
 */
@RestController
class RunController {

	private static final Log logger = LogFactory.getLog(RunController.class);

	private final HostRuns runs;

	private final List<RunCleanup> cleanups;

	RunController(HostRuns runs, List<RunCleanup> cleanups) {
		this.runs = runs;
		this.cleanups = cleanups;
	}

	/**
	 * @param repo the repository's name, for a host that no longer has the run open (the
	 * deployer names the dev app after it)
	 */
	@DeleteMapping(HostPaths.RUN)
	ResponseEntity<Void> release(@PathVariable String runId, @RequestParam(required = false) @Nullable String repo,
			Authentication authentication) {
		RunUser user = RunUser.of(authentication);
		HostRun run = this.runs.find(runId).orElse(null);
		if (run != null && !run.ownerId().equals(user.id())) {
			return ResponseEntity.status(403).build();
		}
		Repo known = (run != null) ? run.repo() : null;
		String repoName = (repo != null) ? repo : (known != null) ? known.name() : null;
		for (RunCleanup cleanup : this.cleanups) {
			try {
				cleanup.cleanUp(run, runId, repoName, user);
			}
			catch (RuntimeException ex) {
				logger.warn("Cleanup of run " + runId + " failed; releasing it anyway", ex);
			}
		}
		this.runs.release(runId, user.id());
		return ResponseEntity.noContent().build();
	}

}
