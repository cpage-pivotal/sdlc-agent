package org.tanzu.sdlc.host.run;

import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.host.identity.RunUser;

/**
 * What a role does before a run is released at the orchestrator's request, as the user:
 * the deployer deletes the run's dev app.
 */
@FunctionalInterface
public interface RunCleanup {

	/**
	 * @param run the run, if this host still has it open
	 * @param runId the run's id
	 * @param repoName the repository's name, from the request or the run
	 * @param user who asked for the release
	 */
	void cleanUp(@Nullable HostRun run, String runId, @Nullable String repoName, RunUser user);

}
