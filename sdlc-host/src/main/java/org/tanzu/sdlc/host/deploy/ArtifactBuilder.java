package org.tanzu.sdlc.host.deploy;

import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import org.tanzu.sdlc.host.toolchain.RunEnvironment;
import org.tanzu.sdlc.host.workspace.InstalledSkills;

/**
 * Builds what a dev deployment pushes, from the run's clone:
 * <ul>
 * <li>a Maven project, with its wrapper: {@code ./mvnw -B -DskipTests package}, and the
 * runnable jar from {@code target};</li>
 * <li>a Gradle project, with its wrapper: {@code ./gradlew bootJar} (or
 * {@code assemble}), and the jar from {@code build/libs};</li>
 * <li>anything else: the source tree as a zip, for a buildpack that builds from source
 * (Node, Python, Go, static files), without the skills the agent harness installed into
 * the clone.</li>
 * </ul>
 * Builds run with the run's toolchain environment, and their output is kept in a log
 * next to the artifact.
 */
final class ArtifactBuilder {

	private static final Set<String> NOT_SOURCE = Set.of(".git", "node_modules", "target", "build", ".gradle");

	private final Duration timeout;

	ArtifactBuilder(Duration timeout) {
		this.timeout = timeout;
	}

	/**
	 * Builds the clone's artifact into the given directory.
	 * @throws BuildFailedException if the build failed, with the end of its output
	 */
	Artifact build(Path repository, Path into, RunEnvironment environment) {
		try {
			Files.createDirectories(into);
			if (Files.isRegularFile(repository.resolve("pom.xml"))) {
				requireWrapper(repository, "mvnw", "Maven");
				run(repository, into, environment, List.of("./mvnw", "-B", "-DskipTests", "package"));
				return jar(repository.resolve("target"), into, "Maven");
			}
			if (Files.isRegularFile(repository.resolve("build.gradle"))
					|| Files.isRegularFile(repository.resolve("build.gradle.kts"))) {
				requireWrapper(repository, "gradlew", "Gradle");
				String task = Files.readString(gradleBuild(repository)).contains("org.springframework.boot")
						? "bootJar" : "assemble";
				run(repository, into, environment, List.of("./gradlew", "--no-daemon", "-x", "test", task));
				return jar(repository.resolve("build").resolve("libs"), into, "Gradle");
			}
			return source(repository, into);
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

	private static Path gradleBuild(Path repository) {
		Path kts = repository.resolve("build.gradle.kts");
		return Files.isRegularFile(kts) ? kts : repository.resolve("build.gradle");
	}

	private static void requireWrapper(Path repository, String wrapper, String tool) {
		if (!Files.isRegularFile(repository.resolve(wrapper))) {
			throw new BuildFailedException(
					"The repository builds with " + tool + " but has no " + wrapper + ", and the host has no " + tool,
					"");
		}
		repository.resolve(wrapper).toFile().setExecutable(true);
	}

	private void run(Path repository, Path into, RunEnvironment environment, List<String> command)
			throws IOException {
		Path log = into.resolve("build.log");
		ProcessBuilder builder = new ProcessBuilder(command).directory(repository.toFile())
			.redirectErrorStream(true)
			.redirectOutput(log.toFile());
		environment.applyTo(builder.environment());
		Process process = builder.start();
		try {
			if (!process.waitFor(this.timeout.toMillis(), TimeUnit.MILLISECONDS)) {
				process.descendants().forEach(ProcessHandle::destroyForcibly);
				process.destroyForcibly();
				throw new BuildFailedException("The build took longer than " + this.timeout, tail(log));
			}
		}
		catch (InterruptedException ex) {
			process.descendants().forEach(ProcessHandle::destroyForcibly);
			process.destroyForcibly();
			Thread.currentThread().interrupt();
			throw new BuildFailedException("The build was interrupted", tail(log));
		}
		if (process.exitValue() != 0) {
			throw new BuildFailedException("`" + String.join(" ", command) + "` failed", tail(log));
		}
	}

	/**
	 * The runnable jar: the largest that isn't a plain, sources, javadoc or pre-repackage
	 * jar.
	 */
	private static Artifact jar(Path directory, Path into, String tool) throws IOException {
		if (!Files.isDirectory(directory)) {
			throw new BuildFailedException("The " + tool + " build left no " + directory.getFileName() + " directory",
					"");
		}
		try (Stream<Path> files = Files.list(directory)) {
			Path jar = files.filter(Files::isRegularFile)
				.filter(f -> f.getFileName().toString().endsWith(".jar"))
				.filter(f -> !f.getFileName().toString().matches(".*-(plain|sources|javadoc|tests)\\.jar"))
				.max(Comparator.comparingLong(ArtifactBuilder::size))
				.orElseThrow(() -> new BuildFailedException("The " + tool + " build made no jar", ""));
			Path artifact = into.resolve(jar.getFileName());
			Files.copy(jar, artifact, StandardCopyOption.REPLACE_EXISTING);
			return new Artifact(artifact, Artifact.Kind.JAR, tool + " jar " + jar.getFileName());
		}
	}

	/**
	 * The source tree, without git's files, build output, or the skills the agent harness
	 * installed into the clone.
	 */
	private static Artifact source(Path repository, Path into) throws IOException {
		Path zip = into.resolve("source.zip");
		List<Path> files = new ArrayList<>();
		Files.walkFileTree(repository, new SimpleFileVisitor<>() {

			@Override
			public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attributes) {
				boolean skip = !dir.equals(repository) && (NOT_SOURCE.contains(dir.getFileName().toString())
						|| InstalledSkills.isInstalled(repository, dir));
				return skip ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
			}

			@Override
			public FileVisitResult visitFile(Path file, BasicFileAttributes attributes) {
				if (attributes.isRegularFile()) {
					files.add(file);
				}
				return FileVisitResult.CONTINUE;
			}

		});
		try (OutputStream out = Files.newOutputStream(zip); ZipOutputStream entries = new ZipOutputStream(out)) {
			for (Path file : files) {
				entries.putNextEntry(new ZipEntry(repository.relativize(file).toString().replace('\\', '/')));
				Files.copy(file, entries);
				entries.closeEntry();
			}
		}
		return new Artifact(zip, Artifact.Kind.SOURCE, "the source tree (" + files.size() + " files)");
	}

	private static long size(Path file) {
		try {
			return Files.size(file);
		}
		catch (IOException ex) {
			return 0;
		}
	}

	private static String tail(Path log) {
		try {
			List<String> lines = Files.readAllLines(log);
			return String.join("\n", lines.subList(Math.max(0, lines.size() - 40), lines.size()));
		}
		catch (IOException ex) {
			return "";
		}
	}

	/**
	 * What a dev deployment pushes.
	 *
	 * @param file the jar or the zip
	 * @param kind which
	 * @param description what it is, for the agent
	 */
	record Artifact(Path file, Kind kind, String description) {

		enum Kind {

			/** A runnable jar, for the Java buildpack. */
			JAR,

			/** The source tree, for a buildpack that builds from source. */
			SOURCE

		}

	}

	/**
	 * A build that failed: a result for the approver to see, not a host failure.
	 */
	static final class BuildFailedException extends RuntimeException {

		private final String output;

		BuildFailedException(String message, String output) {
			super(message);
			this.output = output;
		}

		String output() {
			return this.output;
		}

	}

}
