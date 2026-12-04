/**
 * The Agent Credential Broker client the orchestrator and the agent hosts share. Each app
 * calls the broker with its own CF instance identity (mTLS), so a delegation names the
 * app that acts for the user; the user is the subject of the OIDC token exchanged for it.
 */
@NullMarked
package org.tanzu.sdlc.broker;

import org.jspecify.annotations.NullMarked;
