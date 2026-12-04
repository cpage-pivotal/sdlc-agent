package org.tanzu.sdlc.host.toolchain;

import java.nio.file.Path;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.failure.TaskFailedException;

/**
 * Gives a run the toolchains its clone asks for.
 */
public final class RunToolchains {

	/** The failure code of a toolchain that could not be installed. */
	public static final String TOOLCHAIN_UNAVAILABLE = "toolchain_unavailable";

	private static final Log logger = LogFactory.getLog(RunToolchains.class);

	private final boolean enabled;

	private final int defaultJava;

	private final Toolchains toolchains;

	private final Path caches;

	public RunToolchains(boolean enabled, int defaultJava, Toolchains toolchains, Path caches) {
		this.enabled = enabled;
		this.defaultJava = defaultJava;
		this.toolchains = toolchains;
		this.caches = caches;
	}

	/**
	 * The environment of a run on the given clone, its toolchains installed.
	 * @throws TaskFailedException {@value #TOOLCHAIN_UNAVAILABLE} if one could not be
	 * installed
	 */
	public RunEnvironment prepare(Path repository) {
		if (!this.enabled) {
			return RunEnvironment.none();
		}
		ToolchainRequirements requirements = ToolchainRequirements.read(repository, this.defaultJava);
		try {
			Path javaHome = this.toolchains.jdk(requirements.java());
			Path nodeHome = requirements.node() ? this.toolchains.node(requirements.nodeVersion()) : null;
			return RunEnvironment.of(javaHome, nodeHome, this.caches, System.getenv("PATH"));
		}
		catch (RuntimeException ex) {
			logger.warn("Could not install the toolchains of " + requirements, ex);
			throw new TaskFailedException(new FailureReason(TOOLCHAIN_UNAVAILABLE,
					"Could not install Java " + requirements.java()
							+ (requirements.node() ? " and Node " + requirements.nodeVersion() : "") + ": "
							+ ex.getMessage()),
					ex);
		}
	}

}
