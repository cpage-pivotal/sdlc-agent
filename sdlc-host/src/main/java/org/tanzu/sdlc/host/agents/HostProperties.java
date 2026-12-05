package org.tanzu.sdlc.host.agents;

import org.jspecify.annotations.Nullable;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The host's role, from {@code SDLC_HOST_ROLE}.
 *
 * @param role the pipeline role this host plays
 * @param runtime the ACP runtime its agents run on ({@code SDLC_HOST_RUNTIME}): the
 * role's own (goose) when absent, or {@code opencode}, to compare runtimes and models
 */
@ConfigurationProperties("sdlc.host")
public record HostProperties(HostRole role, @Nullable String runtime) {

	public HostProperties {
		if (role == null) {
			throw new IllegalArgumentException("sdlc.host.role (SDLC_HOST_ROLE) must be coder, reviewer or deployer");
		}
		if (runtime != null && runtime.isBlank()) {
			runtime = null;
		}
	}

	/** The id of the runtime the host's agents run on. */
	public String runtimeId() {
		return (this.runtime != null) ? this.runtime : this.role.runtimeId();
	}

}
