package org.tanzu.sdlc.host.toolchain;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A sample repository per build tool and version file.
 */
class ToolchainRequirementsTests {

	@TempDir
	Path repo;

	@Test
	void readsMavensRelease() throws IOException {
		write("pom.xml", "<project><properties><maven.compiler.release>17</maven.compiler.release></properties></project>");
		assertThat(read()).isEqualTo(new ToolchainRequirements(17, false, null));
	}

	@Test
	void readsSpringBootsJavaVersion() throws IOException {
		write("pom.xml", "<project><properties>\n  <java.version>25</java.version>\n</properties></project>");
		assertThat(read().java()).isEqualTo(25);
	}

	@Test
	void readsAnOldStyleJavaVersion() throws IOException {
		write("pom.xml", "<project><properties><java.version>1.8</java.version></properties></project>");
		assertThat(read().java()).isEqualTo(8);
	}

	@Test
	void readsAGradleToolchain() throws IOException {
		write("build.gradle.kts", "java {\n  toolchain {\n    languageVersion = JavaLanguageVersion.of(17)\n  }\n}\n");
		assertThat(read().java()).isEqualTo(17);
	}

	@Test
	void readsGradlesSourceCompatibility() throws IOException {
		write("build.gradle", "java {\n  sourceCompatibility = JavaVersion.VERSION_11\n}\n");
		assertThat(read().java()).isEqualTo(11);
	}

	@Test
	void readsJavaVersionFiles() throws IOException {
		write(".java-version", "temurin-17.0.9\n");
		assertThat(read().java()).isEqualTo(17);
		Files.delete(this.repo.resolve(".java-version"));
		write(".sdkmanrc", "# Enable auto-env\njava=21.0.5-tem\n");
		assertThat(read().java()).isEqualTo(21);
	}

	@Test
	void prefersTheBuildFileToAVersionFile() throws IOException {
		write("pom.xml", "<project><properties><maven.compiler.release>17</maven.compiler.release></properties></project>");
		write(".java-version", "21\n");
		assertThat(read().java()).isEqualTo(17);
	}

	@Test
	void ignoresAPropertyReferenceAndFallsBackToTheDefault() throws IOException {
		write("pom.xml", "<project><properties><java.version>${jdk}</java.version></properties></project>");
		assertThat(read()).isEqualTo(new ToolchainRequirements(21, false, null));
	}

	@Test
	void readsNodeFromNvmrcFirst() throws IOException {
		write("package.json", "{\"engines\": {\"node\": \">=18\"}}");
		write(".nvmrc", "v20.11.0\n");
		assertThat(read()).isEqualTo(new ToolchainRequirements(21, true, "v20.11.0"));
	}

	@Test
	void readsNodeFromEngines() throws IOException {
		write("package.json", "{\"name\": \"shop\", \"engines\": {\"node\": \"^22\"}}");
		assertThat(read()).isEqualTo(new ToolchainRequirements(21, true, "^22"));
	}

	@Test
	void asksForTheCurrentLtsWhenAPackageNamesNoVersion() throws IOException {
		write("package.json", "{\"name\": \"shop\"}");
		assertThat(read()).isEqualTo(new ToolchainRequirements(21, true, null));
	}

	@Test
	void needsNoNodeWithoutAPackage() {
		assertThat(read().node()).isFalse();
	}

	private ToolchainRequirements read() {
		return ToolchainRequirements.read(this.repo, 21);
	}

	private void write(String name, String content) throws IOException {
		Files.writeString(this.repo.resolve(name), content);
	}

}
