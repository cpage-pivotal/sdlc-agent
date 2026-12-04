/**
 * The deployer's dev deployments. The host builds the artifact itself (the Java buildpack
 * doesn't compile source), serves it once on its internal route, and lets the agent
 * decide whether and how to push it through cloud-foundry-mcp, as the user. When the run
 * is released, the host deletes the dev app with the user's CF token.
 */
@NullMarked
package org.tanzu.sdlc.host.deploy;

import org.jspecify.annotations.NullMarked;
