package org.tanzu.sdlc.host.question;

import java.util.List;

import org.tanzu.sdlc.host.agents.HostProperties;
import org.tanzu.sdlc.host.agents.RolePools;
import org.tanzu.sdlc.host.identity.RunDelegations;
import org.tanzu.sdlc.host.run.HostRuns;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(QuestionProperties.class)
class QuestionConfiguration {

	@Bean
	Questions questions(HostProperties host, HostRuns runs, RunDelegations delegations, RolePools pools,
			List<QuestionContext> contexts, QuestionProperties properties) {
		return new Questions(host.role(), runs, delegations, pools, contexts, properties.timeout());
	}

}
