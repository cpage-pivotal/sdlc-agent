package org.tanzu.sdlc.host.toolchain;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Installs from a source of archives built here, standing in for Adoptium and
 * nodejs.org.
 */
class ToolchainsTests {

	private static final Platform LINUX = new Platform("linux", "x64");

	@TempDir
	Path tmp;

	@Test
	void installsAJdkOnceAndAnswersItsHome() throws Exception {
		FakeSource source = new FakeSource();
		source.jdk(17, archive("jdk-17.0.9+9", "bin/java"));
		Toolchains toolchains = new Toolchains(this.tmp.resolve("cache"), source, LINUX);

		Path home = toolchains.jdk(17);
		assertThat(home).isEqualTo(this.tmp.resolve("cache/jdks/17"));
		assertThat(home.resolve("bin/java")).isExecutable();

		assertThat(toolchains.jdk(17)).isEqualTo(home);
		assertThat(source.downloads).hasValue(1);
	}

	@Test
	void installsOnceForConcurrentRuns() throws Exception {
		FakeSource source = new FakeSource();
		source.jdk(21, archive("jdk-21.0.5+11", "bin/java"));
		Toolchains toolchains = new Toolchains(this.tmp.resolve("cache"), source, LINUX);

		List<CompletableFuture<Path>> installs = IntStream.range(0, 4)
			.mapToObj(i -> CompletableFuture.supplyAsync(() -> toolchains.jdk(21)))
			.toList();
		assertThat(installs).extracting(CompletableFuture::join).containsOnly(this.tmp.resolve("cache/jdks/21"));
		assertThat(source.downloads).hasValue(1);
	}

	@Test
	void findsAMacJdksHomeUnderContents() throws Exception {
		FakeSource source = new FakeSource();
		source.jdk(17, archive("jdk-17.0.9+9", "Contents/Home/bin/java"));
		Toolchains toolchains = new Toolchains(this.tmp.resolve("cache"), source, new Platform("mac", "aarch64"));

		assertThat(toolchains.jdk(17)).isEqualTo(this.tmp.resolve("cache/jdks/17/Contents/Home"));
	}

	@Test
	void refusesADownloadThatDoesNotMatchItsChecksum() throws Exception {
		FakeSource source = new FakeSource();
		Path archive = archive("jdk-17.0.9+9", "bin/java");
		source.downloads.set(0);
		source.jdks.put(17, new ToolchainSource.Download(archive.toUri(), "00".repeat(32)));
		Toolchains toolchains = new Toolchains(this.tmp.resolve("cache"), source, LINUX);

		assertThatExceptionOfType(UncheckedIOException.class).isThrownBy(() -> toolchains.jdk(17))
			.withStackTraceContaining("SHA-256");
		assertThat(this.tmp.resolve("cache/jdks/17")).doesNotExist();
		try (var leftovers = Files.list(this.tmp.resolve("cache/jdks"))) {
			assertThat(leftovers).noneMatch(p -> p.getFileName().toString().startsWith(".staging"));
		}
	}

	@Test
	void installsTheNodeReleaseARangeResolvesTo() throws Exception {
		FakeSource source = new FakeSource();
		source.releases.addAll(List.of(new ToolchainSource.NodeRelease("v22.12.0", "Jod"),
				new ToolchainSource.NodeRelease("v20.11.0", "Iron")));
		source.node("v20.11.0", archive("node-v20.11.0-linux-x64", "bin/node"));
		Toolchains toolchains = new Toolchains(this.tmp.resolve("cache"), source, LINUX);

		Path home = toolchains.node("^20");
		assertThat(home).isEqualTo(this.tmp.resolve("cache/node/v20.11.0"));
		assertThat(home.resolve("bin/node")).isExecutable();
	}

	@Test
	void givesARunItsToolchainsAndTheBuildCaches() throws Exception {
		FakeSource source = new FakeSource();
		source.jdk(17, archive("jdk-17.0.9+9", "bin/java"));
		source.releases.add(new ToolchainSource.NodeRelease("v22.12.0", "Jod"));
		source.node("v22.12.0", archive("node-v22.12.0-linux-x64", "bin/node"));
		Path cache = this.tmp.resolve("cache");
		RunToolchains toolchains = new RunToolchains(true, 21, new Toolchains(cache, source, LINUX), cache);
		Path repo = Files.createDirectories(this.tmp.resolve("repo"));
		Files.writeString(repo.resolve("pom.xml"),
				"<project><properties><java.version>17</java.version></properties></project>");
		Files.writeString(repo.resolve("package.json"), "{}");

		Map<String, String> env = toolchains.prepare(repo).values();
		assertThat(env).containsEntry("JAVA_HOME", cache.resolve("jdks/17").toString())
			.containsEntry("GRADLE_USER_HOME", cache.resolve("gradle").toString())
			.containsEntry("MAVEN_OPTS", "-Dmaven.repo.local=" + cache.resolve("m2/repository"))
			.containsKeys("npm_config_cache", "XDG_CACHE_HOME");
		assertThat(env.get("PATH")).startsWith(
				cache.resolve("jdks/17/bin") + java.io.File.pathSeparator + cache.resolve("node/v22.12.0/bin"));
	}

	@Test
	void givesNothingWhenDisabled() {
		RunToolchains toolchains = new RunToolchains(false, 21,
				new Toolchains(this.tmp, new FakeSource(), LINUX), this.tmp);
		assertThat(toolchains.prepare(this.tmp).values()).isEmpty();
	}

	/**
	 * A {@code .tar.gz} holding one directory with one executable file.
	 */
	private Path archive(String top, String executable) throws IOException, InterruptedException {
		Path root = Files.createTempDirectory(this.tmp, "archive");
		Path file = root.resolve(top).resolve(executable);
		Files.createDirectories(file.getParent());
		Files.writeString(file, "#!/bin/sh\necho fake\n");
		file.toFile().setExecutable(true);
		Path archive = this.tmp.resolve(top + "-" + System.nanoTime() + ".tar.gz");
		Process tar = new ProcessBuilder("tar", "-czf", archive.toString(), "-C", root.toString(), top)
			.inheritIO()
			.start();
		assertThat(tar.waitFor()).isZero();
		return archive;
	}

	static final class FakeSource implements ToolchainSource {

		final Map<Integer, Download> jdks = new ConcurrentHashMap<>();

		final Map<String, Download> nodes = new ConcurrentHashMap<>();

		final List<NodeRelease> releases = new ArrayList<>();

		final AtomicInteger downloads = new AtomicInteger();

		void jdk(int major, Path archive) {
			this.jdks.put(major, new Download(archive.toUri(), sha256(archive)));
		}

		void node(String version, Path archive) {
			this.nodes.put(version, new Download(archive.toUri(), sha256(archive)));
		}

		@Override
		public Download jdk(int major, Platform platform) throws IOException {
			Download download = this.jdks.get(major);
			if (download == null) {
				throw new IOException("No JDK " + major);
			}
			return download;
		}

		@Override
		public List<NodeRelease> nodeReleases() {
			return this.releases;
		}

		@Override
		public Download node(String version, Platform platform) throws IOException {
			Download download = this.nodes.get(version);
			if (download == null) {
				throw new IOException("No Node " + version);
			}
			return download;
		}

		@Override
		public InputStream open(URI url) throws IOException {
			this.downloads.incrementAndGet();
			return Files.newInputStream(Path.of(url));
		}

		private static String sha256(Path file) {
			try {
				return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
			}
			catch (Exception ex) {
				throw new IllegalStateException(ex);
			}
		}

	}

}
