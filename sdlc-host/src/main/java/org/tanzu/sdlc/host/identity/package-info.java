/**
 * Who a run is for. The host is an OAuth2 resource server that takes the user's token the
 * orchestrator forwards, and only from the orchestrator ({@code azp}). It exchanges that
 * token with the credential broker, over mTLS with its own instance identity, for a
 * delegation per user and run, from which it gets the user's credential for each system
 * its role needs: GitHub for the host's own git calls, and the MCP servers of its agent.
 */
@NullMarked
package org.tanzu.sdlc.host.identity;

import org.jspecify.annotations.NullMarked;
