package org.tanzu.sdlc.host.deploy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springaicommunity.acp.harness.skill.SkillInstaller;
import org.tanzu.sdlc.host.deploy.ArtifactBuilder.Artifact;
import org.tanzu.sdlc.host.deploy.ArtifactBuilder.BuildFailedException;
import org.tanzu.sdlc.host.toolchain.RunEnvironment;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;

/**
 * Builds with wrappers that stand in for Maven and Gradle.
 */
class ArtifactBuilderTests {

	@TempDir
	Path repo;

	@TempDir
	Path out;

	private final ArtifactBuilder builder = new ArtifactBuilder(Duration.ofSeconds(30));

	@Test
	void takesMavensRunnableJar() throws IOException {
		Files.writeString(this.repo.resolve("pom.xml"), "<project/>");
		wrapper("mvnw", """
				mkdir -p target
				echo "$@" > target/args
				head -c 2000 /dev/zero > target/shop-0.1.jar
				head -c 100 /dev/zero > target/shop-0.1-sources.jar
				head -c 9000 /dev/zero > target/shop-0.1-tests.jar
				""");

		Artifact artifact = this.builder.build(this.repo, this.out, RunEnvironment.none());
		assertThat(artifact.kind()).isEqualTo(Artifact.Kind.JAR);
		assertThat(artifact.file()).isEqualTo(this.out.resolve("shop-0.1.jar")).hasSize(2000);
		assertThat(this.repo.resolve("target/args")).content().contains("-DskipTests package");
	}

	@Test
	void runsTheBuildWithTheRunsToolchain() throws IOException {
		Files.writeString(this.repo.resolve("pom.xml"), "<project/>");
		wrapper("mvnw", """
				mkdir -p target
				echo "$JAVA_HOME" > target/java-home
				head -c 10 /dev/zero > target/shop.jar
				""");

		this.builder.build(this.repo, this.out, new RunEnvironment(java.util.Map.of("JAVA_HOME", "/jdks/17")));
		assertThat(this.repo.resolve("target/java-home")).content().isEqualToIgnoringNewLines("/jdks/17");
	}

	@Test
	void takesASpringBootGradleProjectsBootJar() throws IOException {
		Files.writeString(this.repo.resolve("build.gradle.kts"), "plugins { id(\"org.springframework.boot\") }");
		wrapper("gradlew", """
				mkdir -p build/libs
				echo "$@" > build/args
				head -c 500 /dev/zero > build/libs/shop.jar
				head -c 900 /dev/zero > build/libs/shop-plain.jar
				""");

		Artifact artifact = this.builder.build(this.repo, this.out, RunEnvironment.none());
		assertThat(artifact.file().getFileName()).hasToString("shop.jar");
		assertThat(this.repo.resolve("build/args")).content().contains("bootJar");
	}

	@Test
	void reportsAFailedBuildWithTheEndOfItsOutput() throws IOException {
		Files.writeString(this.repo.resolve("pom.xml"), "<project/>");
		wrapper("mvnw", """
				echo "[ERROR] COMPILATION ERROR : App.java:[3,1] ';' expected"
				exit 1
				""");

		assertThatExceptionOfType(BuildFailedException.class)
			.isThrownBy(() -> this.builder.build(this.repo, this.out, RunEnvironment.none()))
			.satisfies(ex -> assertThat(ex.output()).contains("COMPILATION ERROR"));
	}

	@Test
	void refusesAMavenProjectWithoutItsWrapper() throws IOException {
		Files.writeString(this.repo.resolve("pom.xml"), "<project/>");
		assertThatExceptionOfType(BuildFailedException.class)
			.isThrownBy(() -> this.builder.build(this.repo, this.out, RunEnvironment.none()))
			.withMessageContaining("no mvnw");
	}

	@Test
	void zipsAnythingElsesSourceWithoutGitOrDependencies() throws IOException {
		Files.writeString(this.repo.resolve("package.json"), "{}");
		Files.createDirectories(this.repo.resolve("src"));
		Files.writeString(this.repo.resolve("src/index.js"), "console.log('hi')");
		Files.createDirectories(this.repo.resolve(".git"));
		Files.writeString(this.repo.resolve(".git/config"), "[core]");
		Files.createDirectories(this.repo.resolve("node_modules/left-pad"));
		Files.writeString(this.repo.resolve("node_modules/left-pad/index.js"), "x");

		Artifact artifact = this.builder.build(this.repo, this.out, RunEnvironment.none());
		assertThat(artifact.kind()).isEqualTo(Artifact.Kind.SOURCE);
		assertThat(entries(artifact.file())).containsExactlyInAnyOrder("package.json", "src/index.js");
	}

	@Test
	void leavesTheSkillsTheHarnessInstalledOutOfTheSource() throws IOException {
		Files.writeString(this.repo.resolve("package.json"), "{}");
		Path installed = this.repo.resolve(".agents/skills/cf-dev-deploy");
		Files.createDirectories(installed);
		Files.writeString(installed.resolve("SKILL.md"), "x");
		Files.writeString(installed.resolve(SkillInstaller.MARKER), "x");
		// The repository's own skill is its source like any other file
		Files.createDirectories(this.repo.resolve(".agents/skills/own"));
		Files.writeString(this.repo.resolve(".agents/skills/own/SKILL.md"), "x");

		Artifact artifact = this.builder.build(this.repo, this.out, RunEnvironment.none());
		assertThat(entries(artifact.file())).containsExactlyInAnyOrder("package.json", ".agents/skills/own/SKILL.md");
	}

	private void wrapper(String name, String script) throws IOException {
		Path wrapper = this.repo.resolve(name);
		Files.writeString(wrapper, "#!/bin/sh\nset -e\n" + script);
	}

	private static List<String> entries(Path zip) throws IOException {
		List<String> names = new ArrayList<>();
		try (ZipInputStream in = new ZipInputStream(Files.newInputStream(zip))) {
			for (ZipEntry entry = in.getNextEntry(); entry != null; entry = in.getNextEntry()) {
				names.add(entry.getName());
			}
		}
		return names;
	}

}
