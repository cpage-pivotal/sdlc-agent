package org.tanzu.sdlc.host.toolchain;

import java.util.Locale;

/**
 * The operating system and architecture toolchains are installed for.
 *
 * @param os {@code linux} or {@code mac}
 * @param arch {@code x64} or {@code aarch64}
 */
public record Platform(String os, String arch) {

	/**
	 * This JVM's platform.
	 */
	public static Platform current() {
		String name = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
		String arch = System.getProperty("os.arch", "").toLowerCase(Locale.ROOT);
		return new Platform(name.contains("mac") ? "mac" : "linux",
				(arch.equals("aarch64") || arch.equals("arm64")) ? "aarch64" : "x64");
	}

	/** The OS as nodejs.org names it. */
	String nodeOs() {
		return "mac".equals(this.os) ? "darwin" : "linux";
	}

	/** The architecture as nodejs.org names it. */
	String nodeArch() {
		return "aarch64".equals(this.arch) ? "arm64" : "x64";
	}

}
