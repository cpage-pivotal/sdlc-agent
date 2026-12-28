package org.tanzu.sdlc.host.agents;

import io.micrometer.observation.ObservationRegistry;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.observation.AcpHarnessObservations;
import org.springaicommunity.acp.harness.observation.MicrometerAcpHarnessObservations;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The runtimes the pipeline's roles run on ({@link AgentRuntime}), and the harness
 * properties every run's settings start from. {@code roles/<role>.yaml} picks the
 * runtime, whose CLI must be on the path (its supply buildpack, in the manifest).
 *
 * <p>
 * acp-spring's {@code AcpAutoConfiguration} is excluded (application.yaml) because it
 * builds one client for the whole application with a fixed workspace. Here every run
 * gets its own pool, rooted at that run's workspace, so the runtimes are declared
 * directly and {@link AcpProperties} is bound as the template that {@code RolePools}
 * narrows per run. The exclusion takes acp-spring's metrics with it, so they are declared
 * here too.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AcpProperties.class)
class AgentRuntimes {

	@Bean
	AgentRuntime gooseAgentRuntime() {
		return new GooseAgentRuntime();
	}

	@Bean
	AgentRuntime openCodeAgentRuntime() {
		return new OpenCodeAgentRuntime();
	}

	/** Reports each turn and tool call to Micrometer. */
	@Bean
	AcpHarnessObservations acpHarnessObservations(ObjectProvider<ObservationRegistry> registry) {
		return new MicrometerAcpHarnessObservations(registry.getIfAvailable(() -> ObservationRegistry.NOOP));
	}

}
