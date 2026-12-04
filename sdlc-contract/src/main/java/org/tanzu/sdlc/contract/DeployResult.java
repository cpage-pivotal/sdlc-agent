package org.tanzu.sdlc.contract;

import org.jspecify.annotations.Nullable;

/**
 * How a dev deployment went. A repository that isn't deployable (a library, say) is a
 * result, not a failure: {@code deployed} is false and {@code reason} says why.
 *
 * @param deployed whether the app is running
 * @param appName the dev app's name, {@code dev-<repo>-<run>}, also when it wasn't
 * deployed: cleanup deletes it if it exists
 * @param url where the approver can try it, when deployed
 * @param reason what happened, for people
 */
public record DeployResult(boolean deployed, String appName, @Nullable String url, String reason) {

	public DeployResult {
		Contract.requireText(appName, "appName");
		reason = (reason != null) ? reason : "";
	}

	public static DeployResult skipped(String appName, String reason) {
		return new DeployResult(false, appName, null, reason);
	}

}
