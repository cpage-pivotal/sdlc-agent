/**
 * Who a run is for, and what it may do as them. Users sign in with OIDC (Keycloak, the
 * issuer the credential broker trusts); the orchestrator keeps each user's access token
 * fresh ({@link org.tanzu.sdlc.identity.UserTokens}) and forwards it to the agent hosts
 * on every A2A call. Its own calls to GitHub use the user's credential from the broker,
 * through a delegation that names the orchestrator as the agent
 * ({@link org.tanzu.sdlc.identity.UserCredentials}). Before a run starts,
 * {@link org.tanzu.sdlc.identity.GrantCheck} makes sure the user has granted every system
 * the pipeline needs.
 */
@NullMarked
package org.tanzu.sdlc.identity;

import org.jspecify.annotations.NullMarked;
