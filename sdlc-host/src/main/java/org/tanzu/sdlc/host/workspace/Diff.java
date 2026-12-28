package org.tanzu.sdlc.host.workspace;

import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * Changes between two commits.
 *
 * @param from the earlier commit
 * @param files what changed, file by file
 * @param patch the unified diff, or null if it was longer than asked for
 */
public record Diff(String from, List<FileChange> files, @Nullable String patch) {

	public boolean isEmpty() {
		return this.files.isEmpty();
	}

	/**
	 * One file's change.
	 *
	 * @param path the file's path (the old one for a deletion)
	 * @param change add, modify, delete, rename or copy
	 * @param added lines added
	 * @param removed lines removed
	 */
	public record FileChange(String path, String change, int added, int removed) {

	}

}
