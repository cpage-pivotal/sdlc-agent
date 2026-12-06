package org.tanzu.sdlc.pipeline;

import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.github.GitHubClient;
import org.tanzu.sdlc.identity.UserTokens;
import org.tanzu.sdlc.triage.Triage;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(PipelineProperties.class)
class PipelineConfiguration {

	@Bean
	JdbcCheckpointStore checkpointStore(JdbcClient jdbc) {
		return new JdbcCheckpointStore(jdbc);
	}

	@Bean
	PipelineGraph pipelineGraph(Triage triage, GitHubClient github, JdbcCheckpointStore checkpoints,
			PipelineProperties properties) {
		return new PipelineGraph(triage, github::openPullRequest, github::deleteBranch, checkpoints, properties);
	}

	@Bean
	PipelineRunner pipelineRunner(PipelineGraph graph, RunAgents.Factory agents, UserTokens tokens,
			JdbcCheckpointStore checkpoints, ObjectProvider<PipelineListener> listeners) {
		return new PipelineRunner(graph, agents, tokens, checkpoints, listeners.orderedStream().toList());
	}

}
