package org.tanzu.sdlc.question;

import java.time.Clock;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.run.RunEvents;
import org.tanzu.sdlc.run.Runs;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.simple.JdbcClient;

@Configuration(proxyBeanMethods = false)
class QuestionConfiguration {

	private static final Log logger = LogFactory.getLog(QuestionConfiguration.class);

	@Bean
	QuestionRepository questionRepository(JdbcClient jdbc) {
		return new QuestionRepository(jdbc, Clock.systemUTC());
	}

	@Bean
	Questions questions(Runs runs, RunAgents.Factory agents, QuestionRepository repository, RunEvents events) {
		return new Questions(runs, agents, repository, events);
	}

	@Bean
	ApplicationRunner failInterruptedQuestions(Questions questions) {
		return args -> {
			int interrupted = questions.failInterrupted();
			if (interrupted > 0) {
				logger.warn(interrupted + " question(s) were being answered when the orchestrator stopped");
			}
		};
	}

}
