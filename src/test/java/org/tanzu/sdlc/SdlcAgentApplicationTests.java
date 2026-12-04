package org.tanzu.sdlc;

import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.client.AcpHarnessClient;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class SdlcAgentApplicationTests {

	@Autowired
	ApplicationContext context;

	@Autowired
	JdbcClient jdbc;

	@Test
	void declaresBothRuntimesAndNoApplicationWideClient() {
		Map<String, AcpHarnessRuntime> runtimes = context.getBeansOfType(AcpHarnessRuntime.class);
		assertThat(runtimes.values()).extracting(AcpHarnessRuntime::id).containsExactlyInAnyOrder("goose", "codex");
		assertThat(context.getBeanNamesForType(AcpHarnessClient.class)).isEmpty();
	}

	@Test
	void bindsHarnessPropertiesAsTheRoleTemplate() {
		AcpProperties properties = context.getBean(AcpProperties.class);
		assertThat(properties.environment().inherit()).isFalse();
		assertThat(properties.timeout()).hasMinutes(15);
	}

	@Test
	void migratesTheSchema() {
		List<String> tables = jdbc
			.sql("SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'")
			.query(String.class)
			.list();
		assertThat(tables).contains("runs", "run_events", "checkpoints");
	}

}
