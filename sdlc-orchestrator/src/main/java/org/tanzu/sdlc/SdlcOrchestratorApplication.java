package org.tanzu.sdlc;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Ticket in, reviewed and approved pull request out.
 *
 * <p>
 * A Spring AI Agent graph drives ACP coding agents (goose: the coder, two read-only
 * reviewers and the deployer) through triage, implementation, review, a dev deploy and a
 * human approval, then opens the pull request as the user who started the run. The
 * agents run on their own hosts ({@code sdlc-host}), which the graph's remote nodes reach
 * over A2A with the user's token.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SdlcOrchestratorApplication {

	public static void main(String[] args) {
		SpringApplication.run(SdlcOrchestratorApplication.class, args);
	}

}
