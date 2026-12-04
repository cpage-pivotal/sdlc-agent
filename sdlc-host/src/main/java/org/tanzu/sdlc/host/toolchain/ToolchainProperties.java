package org.tanzu.sdlc.host.toolchain;

import java.net.URI;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where toolchains come from.
 *
 * @param enabled whether runs get a JDK and Node at all; off, the agent has only what
 * the container has
 * @param defaultJava the Java version of a repository that names none
 * @param adoptium the Adoptium API, for JDKs
 * @param nodeDist nodejs.org's distribution directory, for Node
 */
@ConfigurationProperties("sdlc.toolchain")
public record ToolchainProperties(@DefaultValue("true") boolean enabled, @DefaultValue("21") int defaultJava,
		@DefaultValue("https://api.adoptium.net") URI adoptium, @DefaultValue("https://nodejs.org/dist") URI nodeDist) {

}
