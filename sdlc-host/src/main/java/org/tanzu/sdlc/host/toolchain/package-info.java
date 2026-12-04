/**
 * The JDK and Node a repository asks for, installed once on the volume and given to the
 * run's agent through its environment. Cloud Foundry's Java buildpack ships a JRE only,
 * and no Maven, Gradle or Node, so the coder and the deployer bring their own:
 * <ul>
 * <li>{@link org.tanzu.sdlc.host.toolchain.ToolchainRequirements} reads what the clone
 * asks for;</li>
 * <li>{@link org.tanzu.sdlc.host.toolchain.Toolchains} installs it into
 * {@code cache/jdks/<major>} and {@code cache/node/<version>}, from Adoptium and
 * nodejs.org, SHA-256 verified, once for all runs;</li>
 * <li>{@link org.tanzu.sdlc.host.toolchain.RunEnvironment} is the run's
 * {@code JAVA_HOME}, {@code PATH} and build-tool caches, which reach the agent as the
 * tier-3 {@code env} block of its settings.</li>
 * </ul>
 */
@NullMarked
package org.tanzu.sdlc.host.toolchain;

import org.jspecify.annotations.NullMarked;
