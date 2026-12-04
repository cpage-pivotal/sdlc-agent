package org.tanzu.sdlc;

import java.util.List;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.util.ClassUtils;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class SdlcOrchestratorApplicationTests {

	@Autowired
	JdbcClient jdbc;

	@Test
	void migratesTheSchema() {
		List<String> tables = jdbc
			.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'")
			.query(String.class)
			.list();
		assertThat(tables).contains("runs", "run_events", "checkpoints");
	}

	@Test
	void runsNoAgentInProcess() {
		// The agents live on the hosts: an agent's shell must not share a process tree
		// with the orchestrator's OIDC client secret and database credentials.
		assertThat(ClassUtils.isPresent("org.springaicommunity.acp.harness.client.AcpHarnessClient", null)).isFalse();
	}

}
