/**
 * Where runs keep their files: a {@code block-storage} volume when one is bound
 * ({@link org.tanzu.sdlc.host.workspace.WorkspaceVolume}), with a directory per run and
 * caches shared across runs, and each run's clone
 * ({@link org.tanzu.sdlc.host.workspace.RunWorkspace}), which the host clones, commits
 * and pushes with JGit as the user, outside the agent.
 */
@NullMarked
package org.tanzu.sdlc.host.workspace;

import org.jspecify.annotations.NullMarked;
