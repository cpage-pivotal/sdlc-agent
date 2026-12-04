package org.tanzu.sdlc.host.agents;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The host's role, from {@code SDLC_HOST_ROLE}.
 *
 * @param role the pipeline role this host plays
 */
@ConfigurationProperties("sdlc.host")
public record HostProperties(HostRole role) {

	public HostProperties {
		if (role == null) {
			throw new IllegalArgumentException("sdlc.host.role (SDLC_HOST_ROLE) must be coder, reviewer or deployer");
		}
	}

}
