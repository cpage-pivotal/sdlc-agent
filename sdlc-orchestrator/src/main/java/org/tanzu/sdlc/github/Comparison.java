package org.tanzu.sdlc.github;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * What a run's branch changes against its base: the diff the approver reads.
 *
 * <p>
 * GitHub lists at most 300 files of a comparison, and leaves out the patch of a file
 * whose diff is too large or binary; {@code htmlUrl} shows the whole change.
 *
 * @param status {@code ahead}, {@code behind}, {@code diverged} or {@code identical}
 * @param htmlUrl the comparison's page on GitHub
 */
public record Comparison(String base, String head, String status, int aheadBy, int behindBy, int totalCommits,
		String htmlUrl, List<ChangedFile> files) {

	public Comparison {
		files = List.copyOf(files);
	}

	/**
	 * One file the change touches.
	 *
	 * @param previousFilename its name before a rename, null otherwise
	 * @param status {@code added}, {@code removed}, {@code modified}, {@code renamed}, ...
	 * @param patch its unified diff, null when GitHub leaves it out
	 */
	public record ChangedFile(String filename, @Nullable String previousFilename, String status, int additions,
			int deletions, @Nullable String patch) {

	}

}
