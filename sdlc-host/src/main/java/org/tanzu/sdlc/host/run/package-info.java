/**
 * The runs on this host. A run is the pipeline's run, named by the A2A
 * {@code contextId} every call for it carries; each call is a task of it. A run belongs
 * to the user who opened it, holds its workspace and its agents' pool across tasks, and
 * lasts until the orchestrator releases it ({@code DELETE /runs/{runId}}) or it has been
 * idle too long.
 */
@NullMarked
package org.tanzu.sdlc.host.run;

import org.jspecify.annotations.NullMarked;
