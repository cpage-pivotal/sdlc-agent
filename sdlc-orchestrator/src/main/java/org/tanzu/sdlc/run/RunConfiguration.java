package org.tanzu.sdlc.run;

import java.time.Clock;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.tanzu.sdlc.github.GitHubClient;
import org.tanzu.sdlc.identity.GrantCheck;
import org.tanzu.sdlc.pipeline.PipelineRunner;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RunProperties.class)
class RunConfiguration {

	private static final Log logger = LogFactory.getLog(RunConfiguration.class);

	/**
	 * The JSON of the runs' records and events: plain, so that what is stored doesn't
	 * change with the web layer's settings.
	 */
	private static final JsonMapper JSON = JsonMapper.builder().build();

	@Bean
	RunRepository runRepository(JdbcClient jdbc) {
		return new RunRepository(jdbc, JSON, Clock.systemUTC());
	}

	@Bean
	RunEvents runEvents(RunRepository repository, RunProperties properties) {
		return new RunEvents(repository, JSON, Clock.systemUTC(), properties.textFlush());
	}

	@Bean
	RunTracker runTracker(RunRepository repository, RunEvents events) {
		return new RunTracker(repository, events, new RunEventMapper());
	}

	@Bean
	Runs runs(RunRepository repository, RunEvents events, PipelineRunner runner, GrantCheck grants, GitHubClient github,
			RunProperties properties) {
		return new Runs(repository, events, runner, grants, github, Clock.systemUTC(), properties.listLimit());
	}

	/**
	 * Runs recorded as executing when the orchestrator starts were cut off by its last
	 * stop: they fail, to be retried from their last checkpoint.
	 */
	@Bean
	ApplicationRunner failInterruptedRuns(Runs runs) {
		return args -> {
			int interrupted = runs.failInterrupted();
			if (interrupted > 0) {
				logger.warn(interrupted + " run(s) were executing when the orchestrator stopped: "
						+ "marked failed, to be retried");
			}
		};
	}

}
