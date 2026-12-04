package org.tanzu.sdlc.host.workspace;

import java.io.File;
import java.io.OutputStream;

import org.eclipse.jgit.api.errors.JGitInternalException;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.util.FS;
import org.eclipse.jgit.util.FS_POSIX;
import org.eclipse.jgit.util.ProcessResult;
import org.jspecify.annotations.Nullable;

/**
 * A file system on which JGit finds no hooks. The agent can write to the clone's
 * {@code .git/hooks}; a hook run by the host's JGit would run with the host's whole
 * environment, not the agent's narrowed one.
 */
final class NoHooksFs extends FS_POSIX {

	static final FS INSTANCE = new NoHooksFs();

	@Override
	public FS newInstance() {
		return new NoHooksFs();
	}

	@Override
	public @Nullable File findHook(Repository repository, String hookName) {
		return null;
	}

	@Override
	public ProcessResult runHookIfPresent(Repository repository, String hookName, String[] args,
			@Nullable OutputStream outRedirect, @Nullable OutputStream errRedirect, @Nullable String stdinArgs)
			throws JGitInternalException {
		return new ProcessResult(ProcessResult.Status.NOT_PRESENT);
	}

}
