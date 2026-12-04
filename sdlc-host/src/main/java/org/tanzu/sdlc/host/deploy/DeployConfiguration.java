package org.tanzu.sdlc.host.deploy;

import java.time.Clock;
import java.util.List;

import org.tanzu.sdlc.host.agents.RoleAgent;
import org.tanzu.sdlc.host.agents.RunTurns;
import org.tanzu.sdlc.host.identity.RunDelegations;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

/**
 * The deployer role.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "sdlc.host.role", havingValue = "deployer")
@EnableConfigurationProperties(DeployProperties.class)
class DeployConfiguration {

	@Bean
	BitsTokens bitsTokens() {
		return new BitsTokens(Clock.systemUTC());
	}

	@Bean
	Teardown teardown(DeployProperties properties, RunDelegations delegations,
			ObjectProvider<RestClient.Builder> client) {
		return new Teardown(properties, delegations, client.getIfAvailable(RestClient::builder));
	}

	@Bean
	RoleAgent deployerAgent(RunTurns turns, BitsTokens tokens, DeployProperties properties) {
		return new RoleAgent(
				new DeployerAgent(turns, new ArtifactBuilder(properties.buildTimeout()), tokens, properties),
				"Builds a commit of the run's branch and, if it is a deployable app, pushes it to a dev space as "
						+ "the user",
				List.of("deploy", "cloud-foundry"));
	}

}
