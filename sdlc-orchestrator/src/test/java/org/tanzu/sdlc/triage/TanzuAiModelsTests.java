package org.tanzu.sdlc.triage;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;

import org.apache.commons.logging.LogFactory;
import org.junit.jupiter.api.Test;

import org.springframework.boot.SpringApplication;
import org.springframework.mock.env.MockEnvironment;

import static org.assertj.core.api.Assertions.assertThat;

class TanzuAiModelsTests {

	static final String VCAP = """
			{"genai": [{"name": "sdlc-models", "label": "genai", "tags": ["genai"],
			  "credentials": {"endpoint": {"api_base": "https://ai.example.com/plan-a/",
			    "api_key": "key-123", "config_url": "https://ai.example.com/plan-a/config/v1/endpoint"}}}],
			 "postgres": [{"name": "sdlc-db", "credentials": {}}]}""";

	// As tanzu-all-models lists them: an embedding model first
	static final String CATALOG = """
			{"wireFormat": "OPENAI", "advertisedModels": [
			  {"name": "nomic-embed-text-v2-moe", "capabilities": ["EMBEDDING"]},
			  {"name": "gpt-oss-120b", "capabilities": ["CHAT", "TOOLS"]}, {"name": "other", "capabilities": []}]}""";

	private final List<URI> fetched = new ArrayList<>();

	@Test
	void pointsTheChatModelAtTheBoundService() {
		MockEnvironment environment = environment(VCAP).withProperty("spring.ai.openai.api-key", "unset");

		apply(environment);

		assertThat(environment.getProperty("spring.ai.openai.api-key")).isEqualTo("key-123");
		assertThat(environment.getProperty("spring.ai.openai.base-url"))
			.isEqualTo("https://ai.example.com/plan-a/openai/v1");
		assertThat(environment.getProperty("spring.ai.openai.chat.model")).isEqualTo("gpt-oss-120b");
		assertThat(this.fetched).containsExactly(URI.create("https://ai.example.com/plan-a/config/v1/endpoint"));
		assertThat(TanzuAiModels.configured(environment.getProperty("spring.ai.openai.api-key"))).isTrue();
	}

	@Test
	void keepsAConfiguredModel() {
		MockEnvironment environment = environment(VCAP).withProperty("spring.ai.openai.chat.model", "mine");

		apply(environment);

		assertThat(environment.getProperty("spring.ai.openai.chat.model")).isEqualTo("mine");
		assertThat(this.fetched).isEmpty();
	}

	@Test
	void leavesAnExplicitKeyAlone() {
		MockEnvironment environment = environment(VCAP).withProperty("spring.ai.openai.api-key", "sk-own")
			.withProperty("spring.ai.openai.base-url", "https://api.openai.com/v1");

		apply(environment);

		assertThat(environment.getProperty("spring.ai.openai.api-key")).isEqualTo("sk-own");
		assertThat(environment.getProperty("spring.ai.openai.base-url")).isEqualTo("https://api.openai.com/v1");
	}

	@Test
	void doesNothingWithoutABinding() {
		MockEnvironment environment = environment("{\"postgres\": [{\"name\": \"sdlc-db\"}]}");

		apply(environment);

		assertThat(environment.getPropertySources().contains(TanzuAiModels.PROPERTY_SOURCE_NAME)).isFalse();
		assertThat(TanzuAiModels.configured("unset")).isFalse();
		assertThat(TanzuAiModels.configured(" ")).isFalse();
	}

	@Test
	void choosesNoModelWhenTheCatalogCantBeRead() {
		MockEnvironment environment = environment(VCAP);

		new TanzuAiModels(LogFactory.getLog(getClass()), (url, key) -> {
			throw new IOException("HTTP 503");
		}).postProcessEnvironment(environment, new SpringApplication());

		assertThat(environment.getProperty("spring.ai.openai.api-key")).isEqualTo("key-123");
		assertThat(environment.getProperty("spring.ai.openai.chat.model")).isNull();
	}

	private void apply(MockEnvironment environment) {
		new TanzuAiModels(LogFactory.getLog(getClass()), (url, key) -> {
			assertThat(key).isEqualTo("key-123");
			this.fetched.add(url);
			return CATALOG;
		}).postProcessEnvironment(environment, new SpringApplication());
	}

	private static MockEnvironment environment(String vcapServices) {
		return new MockEnvironment().withProperty("VCAP_SERVICES", vcapServices);
	}

}
