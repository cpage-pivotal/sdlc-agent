package org.tanzu.sdlc.triage;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.apache.commons.logging.Log;
import org.jspecify.annotations.Nullable;

import org.springframework.boot.EnvironmentPostProcessor;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.context.config.ConfigDataEnvironmentPostProcessor;
import org.springframework.boot.json.JsonParserFactory;
import org.springframework.boot.logging.DeferredLogFactory;
import org.springframework.core.Ordered;
import org.springframework.core.env.ConfigurableEnvironment;
import org.springframework.core.env.MapPropertySource;
import org.springframework.util.StringUtils;

/**
 * Points triage's chat model at the Tanzu AI Models service bound to the orchestrator on
 * Cloud Foundry, so that binding the service is all the configuration it needs: the
 * binding's {@code api_key} becomes {@code spring.ai.openai.api-key}, its OpenAI API (one
 * segment below {@code api_base}, plus the {@code /v1} the OpenAI SDK expects) becomes
 * {@code spring.ai.openai.base-url}, and the first chat model its catalog
 * ({@code config_url}) advertises becomes {@code spring.ai.openai.chat.model}, unless one
 * is configured. A catalog lists embedding models too (often first), so a model that names
 * its capabilities is taken only if they include {@code CHAT}.
 *
 * <p>
 * The hosts get the same from acp-spring's {@code TanzuAiEnvironmentPostProcessor}; the
 * orchestrator runs no ACP agent, so it reads the binding itself. A key configured
 * explicitly ({@code OPENAI_API_KEY}) wins, with its base URL. Recognised as java-cfenv
 * does: a service labelled {@code genai…} or {@code ai-models…}, or tagged {@code genai},
 * with a complete {@code credentials.endpoint}.
 */
public class TanzuAiModels implements EnvironmentPostProcessor, Ordered {

	/** The value {@code application.yaml} gives the key when none is configured. */
	static final String UNSET = "unset";

	static final String PROPERTY_SOURCE_NAME = "sdlcTanzuAiModels";

	private static final Duration CATALOG_TIMEOUT = Duration.ofSeconds(15);

	/** Reads a service's model catalog; a seam for tests. */
	@FunctionalInterface
	interface Catalogs {

		String fetch(URI configUrl, String apiKey) throws IOException, InterruptedException;

	}

	private final Log logger;

	private final Catalogs catalogs;

	public TanzuAiModels(DeferredLogFactory logs) {
		this(logs.getLog(TanzuAiModels.class), TanzuAiModels::fetch);
	}

	TanzuAiModels(Log logger, Catalogs catalogs) {
		this.logger = logger;
		this.catalogs = catalogs;
	}

	@Override
	public int getOrder() {
		return ConfigDataEnvironmentPostProcessor.ORDER + 10;
	}

	@Override
	public void postProcessEnvironment(ConfigurableEnvironment environment, SpringApplication application) {
		Binding binding = Binding.first(environment.getProperty("VCAP_SERVICES"));
		if (binding == null) {
			return;
		}
		if (configured(environment.getProperty("spring.ai.openai.api-key"))) {
			this.logger.info("A Tanzu AI Models service is bound, but spring.ai.openai.api-key is set; using that");
			return;
		}
		Map<String, Object> properties = new LinkedHashMap<>();
		properties.put("spring.ai.openai.api-key", binding.apiKey());
		properties.put("spring.ai.openai.base-url", binding.openAiBaseUrl());
		String model = environment.getProperty("spring.ai.openai.chat.model");
		if (!StringUtils.hasText(model)) {
			model = firstModel(binding);
			if (model != null) {
				properties.put("spring.ai.openai.chat.model", model);
			}
		}
		environment.getPropertySources().addFirst(new MapPropertySource(PROPERTY_SOURCE_NAME, properties));
		this.logger.info("Triage uses Tanzu AI Models service '" + binding.name() + "'"
				+ ((model != null) ? ", model '" + model + "'" : ""));
	}

	/**
	 * Whether a key is configured: {@code application.yaml} defaults it to
	 * {@value #UNSET}, since the OpenAI auto-configuration refuses an empty one.
	 */
	static boolean configured(@Nullable String apiKey) {
		return StringUtils.hasText(apiKey) && !UNSET.equals(apiKey.strip());
	}

	private @Nullable String firstModel(Binding binding) {
		URI configUrl = binding.configUrl();
		if (configUrl == null) {
			this.logger.warn("Tanzu AI Models service '" + binding.name()
					+ "' publishes no config_url: set spring.ai.openai.chat.model");
			return null;
		}
		try {
			Map<String, Object> catalog = JsonParserFactory.getJsonParser()
				.parseMap(this.catalogs.fetch(configUrl, binding.apiKey()));
			if (catalog.get("advertisedModels") instanceof List<?> models) {
				for (Object entry : models) {
					if (entry instanceof Map<?, ?> advertised && advertised.get("name") instanceof String name
							&& !name.isBlank() && chat(advertised.get("capabilities"))) {
						return name.strip();
					}
				}
			}
			this.logger.warn("Tanzu AI Models service '" + binding.name()
					+ "' advertises no chat model: set spring.ai.openai.chat.model");
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
		}
		catch (IOException | RuntimeException ex) {
			this.logger.warn("Could not read the catalog of Tanzu AI Models service '" + binding.name() + "' ("
					+ ex.getMessage() + "): set spring.ai.openai.chat.model");
		}
		return null;
	}

	static String fetch(URI configUrl, String apiKey) throws IOException, InterruptedException {
		if (!"https".equalsIgnoreCase(configUrl.getScheme())) {
			throw new IOException("config_url is not HTTPS");
		}
		try (HttpClient client = HttpClient.newBuilder().connectTimeout(CATALOG_TIMEOUT).build()) {
			HttpResponse<String> response = client.send(HttpRequest.newBuilder(configUrl)
				.timeout(CATALOG_TIMEOUT)
				.header("Authorization", "Bearer " + apiKey)
				.header("Accept", "application/json")
				.GET()
				.build(), HttpResponse.BodyHandlers.ofString());
			if (response.statusCode() != 200) {
				throw new IOException("HTTP " + response.statusCode());
			}
			return response.body();
		}
	}

	/**
	 * A bound Tanzu AI Models service.
	 */
	record Binding(String name, String apiBase, String apiKey, @Nullable URI configUrl) {

		/** The first complete binding in {@code VCAP_SERVICES}, if any. */
		static @Nullable Binding first(@Nullable String vcapServices) {
			if (vcapServices == null || vcapServices.isBlank()) {
				return null;
			}
			for (Map.Entry<String, Object> offering : JsonParserFactory.getJsonParser()
				.parseMap(vcapServices)
				.entrySet()) {
				if (offering.getValue() instanceof List<?> instances) {
					for (Object instance : instances) {
						if (instance instanceof Map<?, ?> service && isAiModels(offering.getKey(), service)) {
							Binding binding = from(service);
							if (binding != null) {
								return binding;
							}
						}
					}
				}
			}
			return null;
		}

		/**
		 * The OpenAI API: {@code <api_base>/openai/v1}. The OpenAI SDK's base URL ends
		 * with the API version.
		 */
		String openAiBaseUrl() {
			String base = this.apiBase;
			if (!base.toLowerCase(Locale.ROOT).endsWith("/openai")) {
				base = base + "/openai";
			}
			return base + "/v1";
		}

		@Override
		public String toString() {
			return "Binding[" + this.name + ", " + this.apiBase + "]";
		}

		private static boolean isAiModels(String label, Map<?, ?> service) {
			String lower = label.toLowerCase(Locale.ROOT);
			return lower.startsWith("genai") || lower.startsWith("ai-models")
					|| (service.get("tags") instanceof List<?> tags
							&& tags.stream().anyMatch(tag -> "genai".equalsIgnoreCase(String.valueOf(tag))));
		}

		private static @Nullable Binding from(Map<?, ?> service) {
			if (!(service.get("credentials") instanceof Map<?, ?> credentials)
					|| !(credentials.get("endpoint") instanceof Map<?, ?> endpoint)) {
				return null;
			}
			String apiBase = text(endpoint.get("api_base"));
			String apiKey = text(endpoint.get("api_key"));
			if (apiBase == null || apiKey == null) {
				return null;
			}
			while (apiBase.endsWith("/")) {
				apiBase = apiBase.substring(0, apiBase.length() - 1);
			}
			String configUrl = text(endpoint.get("config_url"));
			String name = text(service.get("name"));
			return new Binding((name != null) ? name : "ai-models", apiBase, apiKey,
					(configUrl != null) ? URI.create(configUrl) : null);
		}

		private static @Nullable String text(@Nullable Object value) {
			return (value instanceof String s && !s.isBlank()) ? s.strip() : null;
		}

	}

	/** A model that lists no capabilities is taken as a chat model; one that lists them must include CHAT. */
	private static boolean chat(@Nullable Object capabilities) {
		return !(capabilities instanceof List<?> list) || list.contains("CHAT");
	}

}
