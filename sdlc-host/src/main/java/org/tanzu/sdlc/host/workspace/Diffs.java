package org.tanzu.sdlc.host.workspace;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.DiffFormatter;
import org.eclipse.jgit.diff.Edit;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.revwalk.filter.RevFilter;
import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.host.workspace.Diff.FileChange;

/**
 * Compares commits of a clone.
 */
final class Diffs {

	private Diffs() {
	}

	/**
	 * The changes from one commit to another, a renamed file being one change.
	 * @param maxPatch the longest patch to include; a longer one is left out, and the
	 * files are listed only
	 */
	static Diff between(Repository repository, ObjectId from, ObjectId to, int maxPatch) throws IOException {
		ByteArrayOutputStream out = new ByteArrayOutputStream();
		try (DiffFormatter formatter = new DiffFormatter(out)) {
			List<DiffEntry> entries = scan(formatter, repository, from, to, true);
			List<FileChange> files = new ArrayList<>();
			for (DiffEntry entry : entries) {
				int added = 0;
				int removed = 0;
				for (Edit edit : formatter.toFileHeader(entry).toEditList()) {
					added += edit.getLengthB();
					removed += edit.getLengthA();
				}
				files.add(new FileChange(path(entry), entry.getChangeType().name().toLowerCase(Locale.ROOT), added,
						removed));
			}
			String patch = null;
			if (maxPatch > 0) {
				formatter.format(entries);
				formatter.flush();
				String text = out.toString(StandardCharsets.UTF_8);
				patch = (text.length() <= maxPatch) ? text : null;
			}
			return new Diff(from.name(), files, patch);
		}
	}

	/**
	 * The changes from where a commit left the base branch, none if the base branch isn't
	 * known.
	 * @param baseRef the base branch's full name
	 */
	static Diff sinceBase(Repository repository, String baseRef, ObjectId head, int maxPatch) throws IOException {
		RevCommit mergeBase = mergeBase(repository, baseRef, head);
		return (mergeBase != null) ? between(repository, mergeBase, head, maxPatch)
				: new Diff(head.name(), List.of(), "");
	}

	/**
	 * The files changed from where a commit left the base branch, a renamed file being
	 * two: the one that is gone and the one that is new.
	 * @param baseRef the base branch's full name
	 */
	static List<String> changedFiles(Repository repository, String baseRef, ObjectId head) throws IOException {
		RevCommit mergeBase = mergeBase(repository, baseRef, head);
		if (mergeBase == null) {
			return List.of();
		}
		try (DiffFormatter formatter = new DiffFormatter(new ByteArrayOutputStream())) {
			return scan(formatter, repository, mergeBase, head, false).stream().map(Diffs::path).distinct().toList();
		}
	}

	private static List<DiffEntry> scan(DiffFormatter formatter, Repository repository, ObjectId from, ObjectId to,
			boolean renames) throws IOException {
		formatter.setRepository(repository);
		formatter.setDetectRenames(renames);
		try (RevWalk walk = new RevWalk(repository)) {
			return formatter.scan(walk.parseCommit(from).getTree(), walk.parseCommit(to).getTree());
		}
	}

	private static String path(DiffEntry entry) {
		return (entry.getChangeType() == DiffEntry.ChangeType.DELETE) ? entry.getOldPath() : entry.getNewPath();
	}

	/**
	 * Where the head left the base branch, or null if the base branch isn't known.
	 */
	private static @Nullable RevCommit mergeBase(Repository repository, String baseRef, ObjectId head)
			throws IOException {
		ObjectId base = repository.resolve(baseRef);
		if (base == null) {
			return null;
		}
		try (RevWalk walk = new RevWalk(repository)) {
			walk.setRevFilter(RevFilter.MERGE_BASE);
			walk.markStart(walk.parseCommit(base));
			walk.markStart(walk.parseCommit(head));
			RevCommit found = walk.next();
			return (found != null) ? walk.parseCommit(found) : null;
		}
	}

}
