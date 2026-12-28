package org.tanzu.sdlc.host.run;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.identity.RunUser;
import org.tanzu.sdlc.host.workspace.GitRemotes;
import org.tanzu.sdlc.host.workspace.RunWorkspace;
import org.tanzu.sdlc.host.workspace.WorkspaceVolume;

import org.springframework.beans.factory.DisposableBean;

/**
 * The runs open on this host, by run id.
 *
 * <p>
 * A run is opened by its first task and belongs to that task's user: another user's task
 * for the same run is refused. It is released by the orchestrator, or once it has been
 * idle for {@code sdlc.runs.idle-ttl}, which stops its agents and removes its files. The
 * files of a run this host lost track of (a restart) are removed once they are that old.
 */
public class HostRuns implements DisposableBean {

	private static final Log logger = LogFactory.getLog(HostRuns.class);

	private final WorkspaceVolume volume;

	private final GitRemotes remotes;

	private final RunDelegations delegations;

	private final RunCapacity capacity;

	private final Duration idleTtl;

	private final Clock clock;

	private final Map<String, HostRun> runs = new ConcurrentHashMap<>();

	private final ScheduledExecutorService sweeper;

	public HostRuns(WorkspaceVolume volume, GitRemotes remotes, RunDelegations delegations, RunCapacity capacity,
			Duration idleTtl, Clock clock) {
		this.volume = volume;
		this.remotes = remotes;
		this.delegations = delegations;
		this.capacity = capacity;
		this.idleTtl = idleTtl;
		this.clock = clock;
		this.sweeper = Executors.newSingleThreadScheduledExecutor(runnable -> {
			Thread thread = new Thread(runnable, "sdlc-run-sweeper");
			thread.setDaemon(true);
			return thread;
		});
		long every = Math.max(1, Math.min(idleTtl.toMinutes() / 4, 10));
		this.sweeper.scheduleWithFixedDelay(this::sweep, every, every, TimeUnit.MINUTES);
	}

	/**
	 * The run with the given id, opened for the user if it isn't open yet.
	 * @throws NotTheOwnerException if another user opened it
	 * @throws TaskFailedException {@value RunCapacity#CAPACITY} if a new run doesn't fit
	 * @throws IllegalArgumentException if the id can't name a run
	 */
	public HostRun open(String runId, RunUser user) {
		Path directory = this.volume.run(runId);
		HostRun run = this.runs.compute(runId, (id, existing) -> {
			if (existing != null) {
				return existing;
			}
			this.capacity.check(this.runs.size());
			logger.info("Opening run " + id);
			return new HostRun(id, user.id(), new RunWorkspace(directory, this.remotes), this.clock);
		});
		return owned(run, user);
	}

	/**
	 * The user's run with the given id, if it is open.
	 * @throws NotTheOwnerException if another user opened it
	 */
	public Optional<HostRun> findOwned(String runId, RunUser user) {
		return find(runId).map(run -> owned(run, user));
	}

	private static HostRun owned(HostRun run, RunUser user) {
		if (!run.ownerId().equals(user.id())) {
			throw new NotTheOwnerException(run.id());
		}
		return run;
	}

	/**
	 * The run with the given id, if it is open, whoever opened it.
	 */
	public Optional<HostRun> find(String runId) {
		return Optional.ofNullable(this.runs.get(runId));
	}

	/**
	 * Releases a run: stops its agents, removes its files and forgets its delegations.
	 * Releasing a run that isn't open removes whatever files it left.
	 * @throws NotTheOwnerException if another user opened it, and it was left alone
	 */
	public void release(String runId, RunUser user) {
		release(runId, findOwned(runId, user).orElse(null));
	}

	private void release(String runId, @Nullable HostRun run) {
		Path directory = this.volume.run(runId);
		if (run != null) {
			this.runs.remove(runId, run);
			run.close();
		}
		this.volume.delete(runId);
		this.delegations.release(runId);
		logger.info("Released run " + runId + (Files.exists(directory) ? " (some files remain)" : ""));
	}

	/** The open runs. */
	public List<HostRun> open() {
		return List.copyOf(this.runs.values());
	}

	void sweep() {
		Instant cutoff = this.clock.instant().minus(this.idleTtl);
		try {
			for (HostRun run : this.runs.values()) {
				if (run.idleSince(cutoff)) {
					logger.info("Run " + run.id() + " has been idle since before " + cutoff + "; releasing it");
					release(run.id(), run);
				}
			}
			try (Stream<Path> directories = Files.list(this.volume.root().resolve("runs"))) {
				directories.filter(Files::isDirectory)
					.filter(dir -> !this.runs.containsKey(dir.getFileName().toString()))
					.filter(dir -> modifiedBefore(dir, cutoff))
					.forEach(dir -> this.volume.delete(dir.getFileName().toString()));
			}
		}
		catch (IOException | RuntimeException ex) {
			logger.warn("Could not sweep idle runs", ex);
		}
	}

	private static boolean modifiedBefore(Path directory, Instant cutoff) {
		try {
			return Files.getLastModifiedTime(directory).toInstant().isBefore(cutoff);
		}
		catch (IOException ex) {
			return false;
		}
	}

	/**
	 * Stops every run's agents, leaving their files: a run continues from them after a
	 * restart.
	 */
	@Override
	public void destroy() {
		this.sweeper.shutdownNow();
		this.runs.values().forEach(HostRun::close);
		this.runs.clear();
	}

}
