package org.tanzu.sdlc.host;

import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.boot.AcpProperties;
import org.springaicommunity.acp.harness.client.AcpHarnessClient;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class SdlcHostApplicationTests {

	@Autowired
	ApplicationContext context;

	@Test
	void declaresBothRuntimesAndNoApplicationWideClient() {
		Map<String, AcpHarnessRuntime> runtimes = context.getBeansOfType(AcpHarnessRuntime.class);
		assertThat(runtimes.values()).extracting(AcpHarnessRuntime::id).containsExactlyInAnyOrder("goose", "codex");
		assertThat(context.getBeanNamesForType(AcpHarnessClient.class)).isEmpty();
	}

	@Test
	void bindsHarnessPropertiesAsTheRunTemplate() {
		AcpProperties properties = context.getBean(AcpProperties.class);
		assertThat(properties.environment().inherit()).isFalse();
		assertThat(properties.timeout()).hasMinutes(15);
	}

}
