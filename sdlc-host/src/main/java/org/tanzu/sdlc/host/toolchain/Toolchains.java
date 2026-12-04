package org.tanzu.sdlc.host.toolchain;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.DigestInputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Stream;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.host.toolchain.ToolchainSource.Download;

import org.springframework.util.FileSystemUtils;

/**
 * Installs JDKs into {@code jdks/<major>} and Node into {@code node/<version>} under the
 * cache directory, each once for every run on the volume.
 *
 * <p>
 * An install downloads the archive, checks its SHA-256 against the publisher's, unpacks
 * it next to its final place and moves it there, so a directory that exists is complete.
 * Installs of the same toolchain are serialized by a lock file, across threads and
 * processes, and the second finds the first's result.
 */
public final class Toolchains {

	private static final Log logger = LogFactory.getLog(Toolchains.class);

	private final Path cache;

	private final ToolchainSource source;

	private final Platform platform;

	private final Map<Path, ReentrantLock> locks = new ConcurrentHashMap<>();

	public Toolchains(Path cache, ToolchainSource source, Platform platform) {
		this.cache = cache;
		this.source = source;
		this.platform = platform;
	}

	/**
	 * The {@code JAVA_HOME} of a JDK of the given major version, installed if needed.
	 */
	public Path jdk(int major) {
		Path target = this.cache.resolve("jdks").resolve(Integer.toString(major));
		Path installed = install(target, () -> this.source.jdk(major, this.platform), "JDK " + major);
		return javaHome(installed);
	}

	/**
	 * The home of the Node release a repository asks for, installed if needed.
	 * @param spec a version, range or alias; null for the newest LTS
	 */
	public Path node(@Nullable String spec) {
		String version;
		try {
			version = NodeVersions.resolve(spec, this.source.nodeReleases());
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not list the Node releases", ex);
		}
		Path target = this.cache.resolve("node").resolve(version);
		return install(target, () -> this.source.node(version, this.platform), "Node " + version);
	}

	private Path install(Path target, DownloadLookup lookup, String what) {
		if (Files.isDirectory(target)) {
			return target;
		}
		ReentrantLock lock = this.locks.computeIfAbsent(target, t -> new ReentrantLock());
		lock.lock();
		try (FileChannel channel = FileChannel.open(lockFile(target), StandardOpenOption.CREATE,
				StandardOpenOption.WRITE); FileLock ignored = channel.lock()) {
			if (Files.isDirectory(target)) {
				return target;
			}
			logger.info("Installing " + what + " into " + target);
			Download download = lookup.find();
			Path staging = target.resolveSibling(".staging-" + UUID.randomUUID());
			Files.createDirectories(staging);
			try {
				Path archive = staging.resolve("archive.tar.gz");
				fetch(download, archive);
				Path unpacked = Files.createDirectories(staging.resolve("unpacked"));
				untar(archive, unpacked);
				Files.move(single(unpacked), target, StandardCopyOption.ATOMIC_MOVE);
			}
			finally {
				FileSystemUtils.deleteRecursively(staging);
			}
			return target;
		}
		catch (IOException ex) {
			throw new UncheckedIOException("Could not install " + what, ex);
		}
		finally {
			lock.unlock();
		}
	}

	private Path lockFile(Path target) throws IOException {
		Files.createDirectories(target.getParent());
		return target.resolveSibling(target.getFileName() + ".lock");
	}

	private void fetch(Download download, Path archive) throws IOException {
		MessageDigest sha256;
		try {
			sha256 = MessageDigest.getInstance("SHA-256");
		}
		catch (NoSuchAlgorithmException ex) {
			throw new IllegalStateException(ex);
		}
		try (InputStream in = new DigestInputStream(this.source.open(download.url()), sha256);
				OutputStream out = Files.newOutputStream(archive)) {
			in.transferTo(out);
		}
		String actual = HexFormat.of().formatHex(sha256.digest());
		if (!actual.equalsIgnoreCase(download.sha256())) {
			throw new IOException("The download from " + download.url().getHost() + " does not match its SHA-256");
		}
	}

	/**
	 * Unpacks with the system's {@code tar}, which keeps the archive's symbolic links and
	 * modes ({@code npm} is a link).
	 */
	private static void untar(Path archive, Path into) throws IOException {
		Process process = new ProcessBuilder(List.of("tar", "-xzf", archive.toString(), "-C", into.toString()))
			.redirectErrorStream(true)
			.start();
		try (InputStream output = process.getInputStream()) {
			String text = new String(output.readAllBytes());
			if (!process.waitFor(10, TimeUnit.MINUTES)) {
				process.destroyForcibly();
				throw new IOException("tar did not finish");
			}
			if (process.exitValue() != 0) {
				throw new IOException("tar failed: " + text.strip());
			}
		}
		catch (InterruptedException ex) {
			process.destroyForcibly();
			Thread.currentThread().interrupt();
			throw new IOException("Interrupted while unpacking", ex);
		}
	}

	/** The one directory an archive unpacks to. */
	private static Path single(Path unpacked) throws IOException {
		try (Stream<Path> entries = Files.list(unpacked)) {
			List<Path> all = entries.filter(Files::isDirectory).toList();
			if (all.size() != 1) {
				throw new IOException("Expected the archive to hold one directory, found " + all.size());
			}
			return all.get(0);
		}
	}

	/** A macOS JDK keeps its home under {@code Contents/Home}. */
	private static Path javaHome(Path installed) {
		Path mac = installed.resolve("Contents").resolve("Home");
		return Files.isDirectory(mac) ? mac : installed;
	}

	@FunctionalInterface
	private interface DownloadLookup {

		Download find() throws IOException;

	}

}
