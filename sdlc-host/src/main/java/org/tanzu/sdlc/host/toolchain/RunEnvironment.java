package org.tanzu.sdlc.host.toolchain;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.jspecify.annotations.Nullable;

/**
 * The environment a run's builds see: its JDK and Node first on the {@code PATH}, and the
 * build tools' caches on the volume, shared by every run. The agent gets these values as
 * the tier-3 {@code env} block of its settings, which every adapter applies last, and the
 * deployer's own build gets them too.
 *
 * @param values the variables, in a stable order
 */
public record RunEnvironment(Map<String, String> values) {

	public RunEnvironment {
		values = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(values));
	}

	/**
	 * Nothing added: the agent keeps the container's own tools.
	 */
	public static RunEnvironment none() {
		return new RunEnvironment(Map.of());
	}

	/**
	 * The environment of a run with the given toolchains.
	 * @param javaHome the JDK's home, or null for none
	 * @param nodeHome Node's home, or null for none
	 * @param caches the directory the build tools' caches go under
	 * @param path the {@code PATH} the toolchains go in front of
	 */
	public static RunEnvironment of(@Nullable Path javaHome, @Nullable Path nodeHome, Path caches,
			@Nullable String path) {
		Map<String, String> values = new LinkedHashMap<>();
		List<String> bins = new ArrayList<>();
		if (javaHome != null) {
			values.put("JAVA_HOME", javaHome.toString());
			bins.add(javaHome.resolve("bin").toString());
		}
		if (nodeHome != null) {
			bins.add(nodeHome.resolve("bin").toString());
		}
		if (path != null && !path.isBlank()) {
			bins.add(path);
		}
		if (!bins.isEmpty()) {
			values.put("PATH", String.join(File.pathSeparator, bins));
		}
		values.put("MAVEN_OPTS", "-Dmaven.repo.local=" + caches.resolve("m2").resolve("repository"));
		values.put("GRADLE_USER_HOME", caches.resolve("gradle").toString());
		values.put("npm_config_cache", caches.resolve("npm").toString());
		values.put("XDG_CACHE_HOME", caches.resolve("xdg").toString());
		return new RunEnvironment(values);
	}

	/**
	 * Applies the values to a process's environment.
	 */
	public void applyTo(Map<String, String> environment) {
		environment.putAll(this.values);
	}

}
