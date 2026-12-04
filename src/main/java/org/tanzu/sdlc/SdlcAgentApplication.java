package org.tanzu.sdlc;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Ticket in, reviewed and approved pull request out.
 *
 * <p>
 * A Spring AI Agent graph drives ACP coding agents (goose for the coder and deployer,
 * codex for the reviewers) through triage, implementation, review, a dev deploy and a
 * human approval, then opens the pull request as the user who started the run.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SdlcAgentApplication {

	public static void main(String[] args) {
		SpringApplication.run(SdlcAgentApplication.class, args);
	}

}
