package org.tanzu.sdlc.agents;

import java.net.URI;
import java.time.Duration;
import java.util.Objects;

import org.tanzu.sdlc.contract.Role;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Where the agent hosts are, and how long a run waits for each.
 *
 * @param coder {@code sdlc-coder}
 * @param reviewer {@code sdlc-reviewer}
 * @param deployer {@code sdlc-deployer}
 * @param probeTimeout how long a host has to answer for its agent card, which a run asks
 * for before every call: a host that is down fails the stage at once, rather than when
 * the call's timeout runs out
 * @param releaseTimeout how long a host has to release a run (the deployer deletes the
 * dev app first)
 * @param questionTimeout how long a host has to answer a question: longer than its own
 * {@code sdlc.questions.timeout}, after which it says why there is no answer
 */
@ConfigurationProperties("sdlc.hosts")
public record HostsProperties(Host coder, Host reviewer, Host deployer, @DefaultValue("5s") Duration probeTimeout,
		@DefaultValue("2m") Duration releaseTimeout, @DefaultValue("3m") Duration questionTimeout) {

	public HostsProperties {
		Objects.requireNonNull(coder, "sdlc.hosts.coder must be set");
		Objects.requireNonNull(reviewer, "sdlc.hosts.reviewer must be set");
		Objects.requireNonNull(deployer, "sdlc.hosts.deployer must be set");
	}

	public Host host(Role role) {
		return switch (role) {
			case CODER -> this.coder;
			case REVIEWER -> this.reviewer;
			case DEPLOYER -> this.deployer;
		};
	}

	/**
	 * One host.
	 *
	 * @param url its base URL: the internal route on CF,
	 * {@code http://sdlc-coder.apps.internal:8080}
	 * @param timeout how long a call may take: an agent turn (the harness gives it 15
	 * minutes), plus the clone, the toolchain, and for the deployer the build and the
	 * staging
	 * @param instances how many instances the host runs. With more than one, each run is
	 * pinned to one, which holds its sessions and its workspace: on CF, its internal
	 * route's per-instance name, {@code <index>.sdlc-coder.apps.internal}.
	 */
	public record Host(URI url, Duration timeout, @DefaultValue("1") int instances) {

		public Host {
			Objects.requireNonNull(url, "a host needs a url");
			Objects.requireNonNull(timeout, "a host needs a timeout");
			if (instances < 1) {
				throw new IllegalArgumentException("A host has at least one instance, got " + instances);
			}
		}

	}

}
