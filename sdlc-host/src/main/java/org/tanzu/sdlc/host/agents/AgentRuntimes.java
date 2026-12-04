package org.tanzu.sdlc.host.agents;

import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.codex.CodexRuntime;
import org.springaicommunity.acp.harness.goose.GooseRuntime;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The two ACP runtimes the pipeline's roles run on, and the harness properties every
 * run's settings start from. One codebase serves every role, so both are declared; a
 * host uses the one its role needs.
 *
 * <p>
 * acp-spring's {@code AcpAutoConfiguration} is excluded (application.yaml) because it
 * builds one client for the whole application with a fixed workspace. Here every run
 * gets its own pool, rooted at that run's workspace, so the runtimes are declared
 * directly and {@link AcpProperties} (provider, model, runtime options, environment) is
 * bound as the template that {@code RolePools} narrows per run.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AcpProperties.class)
class AgentRuntimes {

	@Bean
	AcpHarnessRuntime gooseHarnessRuntime() {
		return new GooseRuntime();
	}

	@Bean
	AcpHarnessRuntime codexHarnessRuntime() {
		return new CodexRuntime();
	}

}
