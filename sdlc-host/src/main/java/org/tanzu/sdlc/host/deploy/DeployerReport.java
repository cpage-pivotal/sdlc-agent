package org.tanzu.sdlc.host.deploy;

import org.jspecify.annotations.Nullable;

/**
 * What the deployer answers.
 *
 * @param deployed whether the app is running
 * @param url the app's URL, when it is running
 * @param reason what happened: why it isn't deployable, why the push failed, or what to
 * try in the running app
 */
public record DeployerReport(boolean deployed, @Nullable String url, String reason) {

}
