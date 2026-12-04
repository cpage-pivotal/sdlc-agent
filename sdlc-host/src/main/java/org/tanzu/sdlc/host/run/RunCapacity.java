package org.tanzu.sdlc.host.run;

import org.springframework.util.unit.DataSize;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.host.workspace.WorkspaceVolume;

/**
 * Whether the host can take another run: fewer than {@code sdlc.runs.max-runs} open, and
 * at least {@code sdlc.workspace.min-free} left on the volume.
 */
public final class RunCapacity {

	/** The failure code of a run the host has no room for. */
	public static final String CAPACITY = "capacity";

	private final int maxRuns;

	private final DataSize minFree;

	private final WorkspaceVolume volume;

	public RunCapacity(int maxRuns, DataSize minFree, WorkspaceVolume volume) {
		this.maxRuns = maxRuns;
		this.minFree = minFree;
		this.volume = volume;
	}

	/**
	 * @param open the runs open now
	 * @throws TaskFailedException {@value #CAPACITY} if there is no room for another
	 */
	void check(int open) {
		if (open >= this.maxRuns) {
			throw new TaskFailedException(CAPACITY,
					"This host is busy with " + open + " runs. Try again when one has finished.");
		}
		long free = this.volume.usableSpace();
		if (free < this.minFree.toBytes()) {
			throw new TaskFailedException(CAPACITY, "This host's workspace volume has " + (free >> 20)
					+ " MB left, less than the " + this.minFree.toMegabytes() + " MB a run needs.");
		}
	}

}
