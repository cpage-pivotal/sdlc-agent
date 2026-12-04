package org.tanzu.sdlc.host.workspace;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.regex.Pattern;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.util.FileSystemUtils;
import org.springframework.util.StringUtils;

/**
 * The root of the host's run directories, in this order:
 * <ol>
 * <li>the {@code container_dir} of the first volume mount of a bound
 * {@code block-storage} service in {@code VCAP_SERVICES};</li>
 * <li>{@code sdlc.workspace.root};</li>
 * <li>{@code ./runs}.</li>
 * </ol>
 * Under it, {@code runs/<runId>} holds one run's files, removed when the run is released,
 * and {@code cache} the build tools' caches and the toolchains, shared across runs.
 */
public final class WorkspaceVolume {

	private static final Log logger = LogFactory.getLog(WorkspaceVolume.class);

	/** A run id is an A2A context id: it names a directory, so it is checked. */
	private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,127}");

	private static final String BLOCK_STORAGE = "block-storage";

	private final Path root;

	WorkspaceVolume(Path root) {
		this.root = root.toAbsolutePath().normalize();
		try {
			Files.createDirectories(this.root.resolve("runs"));
			Files.createDirectories(this.root.resolve("cache"));
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Cannot create the workspace under " + this.root, ex);
		}
	}

	/**
	 * The volume, from the environment and the properties.
	 */
	public static WorkspaceVolume resolve(@Nullable String vcapServices, WorkspaceProperties properties) {
		Optional<Path> mounted = mountedVolume(vcapServices);
		if (mounted.isPresent()) {
			logger.info("Run workspaces on the block-storage volume at " + mounted.get());
			return new WorkspaceVolume(mounted.get());
		}
		Path root = (properties.root() != null) ? properties.root() : Path.of("runs");
		logger.info("Run workspaces under " + root.toAbsolutePath() + " (no block-storage volume is bound)");
		return new WorkspaceVolume(root);
	}

	/**
	 * The mount point of the first {@code block-storage} volume in
	 * {@code VCAP_SERVICES}.
	 */
	static Optional<Path> mountedVolume(@Nullable String vcapServices) {
		if (!StringUtils.hasText(vcapServices)) {
			return Optional.empty();
		}
		JsonNode services = new JsonMapper().readTree(vcapServices);
		for (JsonNode instance : services.path(BLOCK_STORAGE)) {
			for (JsonNode mount : instance.path("volume_mounts")) {
				String dir = mount.path("container_dir").asString("");
				if (StringUtils.hasText(dir)) {
					return Optional.of(Path.of(dir));
				}
			}
		}
		return Optional.empty();
	}

	public Path root() {
		return this.root;
	}

	/**
	 * The directory of a run, not created.
	 * @throws IllegalArgumentException if the id can't name a directory
	 */
	public Path run(String runId) {
		if (!RUN_ID.matcher(runId).matches()) {
			throw new IllegalArgumentException("Invalid run id");
		}
		return this.root.resolve("runs").resolve(runId);
	}

	/**
	 * A cache shared across runs, created.
	 */
	public Path cache(String name) {
		Path cache = this.root.resolve("cache").resolve(name);
		try {
			return Files.createDirectories(cache);
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Cannot create the cache " + cache, ex);
		}
	}

	/**
	 * The space left on the volume.
	 */
	public long usableSpace() {
		try {
			return Files.getFileStore(this.root).getUsableSpace();
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	/**
	 * Removes a run's directory.
	 */
	public void delete(String runId) {
		try {
			FileSystemUtils.deleteRecursively(run(runId));
		}
		catch (IOException ex) {
			logger.warn("Could not remove the workspace of run " + runId, ex);
		}
	}

}
