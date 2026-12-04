package org.tanzu.sdlc.host.toolchain;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.List;

import org.jspecify.annotations.Nullable;

/**
 * Where JDKs and Node come from: Adoptium and nodejs.org in production
 * ({@link PublicToolchainSource}), a directory of test archives in tests.
 */
public interface ToolchainSource {

	/**
	 * The latest JDK of a major version, as a {@code .tar.gz}.
	 */
	Download jdk(int major, Platform platform) throws IOException;

	/**
	 * Every Node release, newest first.
	 */
	List<NodeRelease> nodeReleases() throws IOException;

	/**
	 * A Node release, as a {@code .tar.gz}.
	 * @param version the version, e.g. {@code v22.12.0}
	 */
	Download node(String version, Platform platform) throws IOException;

	/**
	 * The bytes of a download.
	 */
	InputStream open(URI url) throws IOException;

	/**
	 * An archive to install.
	 *
	 * @param url where it is
	 * @param sha256 its SHA-256, hex, which the download must match
	 */
	record Download(URI url, String sha256) {

	}

	/**
	 * A Node release.
	 *
	 * @param version the version, e.g. {@code v22.12.0}
	 * @param lts the LTS codename, e.g. {@code Jod}, or null for a release that isn't LTS
	 */
	record NodeRelease(String version, @Nullable String lts) {

	}

}
