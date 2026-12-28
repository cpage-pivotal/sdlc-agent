package org.tanzu.sdlc.host.run;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import org.jspecify.annotations.Nullable;

/**
 * The commits one reviewer of a run was sent.
 */
public final class ReviewLog {

	private final List<String> started = new CopyOnWriteArrayList<>();

	private volatile @Nullable String lastFinished;

	/** Records that the reviewer is starting on a commit. */
	public void started(String sha) {
		this.started.add(sha);
	}

	/**
	 * Records that the reviewer reviewed a commit, so that its next review, in the same
	 * session, can be sent only what changed since.
	 */
	public void finished(String sha) {
		this.lastFinished = sha;
	}

	/** The commit the reviewer last reviewed, if it did. */
	public @Nullable String lastFinished() {
		return this.lastFinished;
	}

	/**
	 * The commits the reviewer was sent, oldest first, with the one it may still be
	 * reviewing last.
	 */
	public List<String> commits() {
		return List.copyOf(this.started);
	}

}
