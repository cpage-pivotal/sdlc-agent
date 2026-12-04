package org.tanzu.sdlc.host;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * An agent host: one pipeline role's ACP agents, reached by the orchestrator over A2A.
 *
 * <p>
 * The same codebase runs as three Cloud Foundry apps, {@code sdlc-coder} (goose),
 * {@code sdlc-reviewer} (codex, plan mode) and {@code sdlc-deployer} (goose), so that an
 * agent's shell can reach only its own host: no OIDC client secret, no database, and only
 * its role's systems. Every turn runs as the user whose token the orchestrator forwarded.
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class SdlcHostApplication {

	public static void main(String[] args) {
		SpringApplication.run(SdlcHostApplication.class, args);
	}

}
