package org.tanzu.sdlc.host.toolchain;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The JDK and Node a clone asks for.
 * <ul>
 * <li>Java, the first found of: {@code maven.compiler.release} or {@code java.version} in
 * {@code pom.xml}; a Gradle toolchain's {@code languageVersion} (or
 * {@code sourceCompatibility}); {@code .java-version}; {@code java=} in
 * {@code .sdkmanrc}. Otherwise the default.</li>
 * <li>Node, when the clone has a {@code package.json}, {@code .nvmrc} or
 * {@code .node-version}: the first found of {@code .nvmrc}, {@code .node-version} and
 * {@code engines.node}. Otherwise the current LTS.</li>
 * </ul>
 *
 * @param java the JDK's major version
 * @param node whether the clone needs Node
 * @param nodeVersion what it asks for: a version, a range ({@code ^20}, {@code >=18}) or
 * an alias ({@code lts/*}), or null for the current LTS
 */
public record ToolchainRequirements(int java, boolean node, @Nullable String nodeVersion) {

	private static final List<Pattern> POM = List.of(
			Pattern.compile("<maven\\.compiler\\.release>\\s*(?:1\\.)?(\\d+)\\s*</maven\\.compiler\\.release>"),
			Pattern.compile("<java\\.version>\\s*(?:1\\.)?(\\d+)\\s*</java\\.version>"));

	private static final List<Pattern> GRADLE = List.of(Pattern.compile("JavaLanguageVersion\\.of\\(\\s*(\\d+)\\s*\\)"),
			Pattern.compile("sourceCompatibility\\s*=\\s*JavaVersion\\.VERSION_(?:1_)?(\\d+)"),
			Pattern.compile("sourceCompatibility\\s*=\\s*['\"]?(?:1\\.)?(\\d+)['\"]?"));

	/** {@code 17}, {@code 17.0.9}, {@code temurin-17.0.9}, {@code 1.8}. */
	private static final Pattern JAVA_VERSION_FILE = Pattern.compile("^(?:[a-z]+-)?(?:1\\.)?(\\d+)");

	private static final Pattern SDKMAN = Pattern.compile("(?m)^\\s*java\\s*=\\s*(?:1\\.)?(\\d+)");

	/**
	 * What the clone at the given path asks for.
	 */
	public static ToolchainRequirements read(Path repository, int defaultJava) {
		int java = javaVersion(repository).orElse(defaultJava);
		boolean node = Files.isRegularFile(repository.resolve("package.json"))
				|| Files.isRegularFile(repository.resolve(".nvmrc"))
				|| Files.isRegularFile(repository.resolve(".node-version"));
		return new ToolchainRequirements(java, node, node ? nodeVersion(repository).orElse(null) : null);
	}

	private static OptionalInt javaVersion(Path repository) {
		Optional<String> pom = read(repository.resolve("pom.xml"));
		if (pom.isPresent()) {
			OptionalInt found = first(pom.get(), POM);
			if (found.isPresent()) {
				return found;
			}
		}
		for (String build : List.of("build.gradle.kts", "build.gradle")) {
			Optional<String> gradle = read(repository.resolve(build));
			if (gradle.isPresent()) {
				OptionalInt found = first(gradle.get(), GRADLE);
				if (found.isPresent()) {
					return found;
				}
			}
		}
		Optional<String> versionFile = read(repository.resolve(".java-version"));
		if (versionFile.isPresent()) {
			Matcher matcher = JAVA_VERSION_FILE.matcher(versionFile.get().strip());
			if (matcher.find()) {
				return OptionalInt.of(Integer.parseInt(matcher.group(1)));
			}
		}
		return read(repository.resolve(".sdkmanrc")).map(SDKMAN::matcher)
			.filter(Matcher::find)
			.map(m -> OptionalInt.of(Integer.parseInt(m.group(1))))
			.orElse(OptionalInt.empty());
	}

	private static Optional<String> nodeVersion(Path repository) {
		for (String file : List.of(".nvmrc", ".node-version")) {
			Optional<String> version = read(repository.resolve(file)).map(String::strip).filter(v -> !v.isEmpty());
			if (version.isPresent()) {
				return Optional.of(version.get().lines().findFirst().orElseThrow().strip());
			}
		}
		return read(repository.resolve("package.json")).flatMap(ToolchainRequirements::engines);
	}

	private static Optional<String> engines(String packageJson) {
		try {
			JsonNode engine = new JsonMapper().readTree(packageJson).path("engines").path("node");
			return engine.isString() ? Optional.of(engine.asString().strip()).filter(v -> !v.isEmpty())
					: Optional.empty();
		}
		catch (RuntimeException ex) {
			return Optional.empty();
		}
	}

	private static OptionalInt first(String text, List<Pattern> patterns) {
		for (Pattern pattern : patterns) {
			Matcher matcher = pattern.matcher(text);
			if (matcher.find()) {
				return OptionalInt.of(Integer.parseInt(matcher.group(1)));
			}
		}
		return OptionalInt.empty();
	}

	private static Optional<String> read(Path file) {
		if (!Files.isRegularFile(file)) {
			return Optional.empty();
		}
		try {
			return Optional.of(Files.readString(file));
		}
		catch (IOException ex) {
			throw new UncheckedIOException(ex);
		}
	}

}
