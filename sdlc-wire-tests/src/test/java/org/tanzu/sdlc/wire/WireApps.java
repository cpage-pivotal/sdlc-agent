package org.tanzu.sdlc.wire;

import java.io.IOException;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.tanzu.sdlc.SdlcOrchestratorApplication;
import org.tanzu.sdlc.broker.CredentialBroker;
import org.tanzu.sdlc.host.SdlcHostApplication;
import org.tanzu.sdlc.host.agents.AgentConnector;

import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.core.type.classreading.MetadataReader;
import org.springframework.core.type.classreading.MetadataReaderFactory;

/**
 * Starts the apps in this JVM, each its own application context on its own port, as
 * close to how each runs on its own as one classpath allows:
 * <ul>
 * <li>each reads its own {@code application.yaml}, not whichever comes first on the
 * classpath;</li>
 * <li>the orchestrator's component scan of {@code org.tanzu.sdlc} leaves out the host's
 * packages, and this module's;</li>
 * <li>each leaves out the other's auto-configuration that its own classpath wouldn't
 * have: the ACP harness in the orchestrator; Flyway and Spring AI's OpenAI models in the
 * hosts.</li>
 * </ul>
 * Settings are given as command-line arguments, which win over the app's own
 * {@code application.yaml}.
 */
final class WireApps {

	/** The orchestrator's OIDC client, the only {@code azp} the hosts accept. */
	static final String ORCHESTRATOR_CLIENT = "sdlc-agent";

	private static final List<String> ACP_AUTO_CONFIGURATIONS = List.of(
			"org.springaicommunity.acp.harness.boot.AcpAutoConfiguration",
			"org.springaicommunity.acp.harness.boot.AcpWebFluxAutoConfiguration",
			"org.springaicommunity.acp.harness.boot.AcpChatModelAutoConfiguration",
			"org.springaicommunity.acp.harness.mcp.oauth.McpOAuthAutoConfiguration",
			"org.springaicommunity.acp.harness.console.ConsoleAutoConfiguration");

	private WireApps() {
	}

	/**
	 * A host in one role, its agents scripted and its broker the given one.
	 */
	static ConfigurableApplicationContext host(String role, Path volume, String issuerUri, AgentConnector agents,
			CredentialBroker broker) {
		List<String> args = new ArrayList<>(common(SdlcHostApplication.class));
		args.addAll(List.of("--sdlc.host.role=" + role, "--sdlc.workspace.root=" + volume,
				"--sdlc.workspace.allowed-repositories=file:", "--sdlc.toolchain.enabled=false",
				"--sdlc.skills.repository=", "--sdlc.identity.issuer-uri=" + issuerUri,
				"--sdlc.identity.orchestrator-client-id=" + ORCHESTRATOR_CLIENT,
				// The host's own exclusions (its application.yaml), and what only the orchestrator has
				"--spring.autoconfigure.exclude=org.springaicommunity.acp.harness.boot.AcpAutoConfiguration,"
						+ "org.springaicommunity.acp.harness.boot.AcpWebFluxAutoConfiguration",
				"--spring.flyway.enabled=false", "--spring.ai.model.chat=none", "--spring.ai.model.embedding=none",
				"--spring.ai.model.image=none", "--spring.ai.model.audio.speech=none",
				"--spring.ai.model.audio.transcription=none", "--spring.ai.model.moderation=none"));
		return new SpringApplicationBuilder(SdlcHostApplication.class).initializers(context -> {
			GenericApplicationContext generic = (GenericApplicationContext) context;
			generic.registerBean("scriptedAgents", AgentConnector.class, () -> agents, bd -> bd.setPrimary(true));
			generic.registerBean("credentialBroker", CredentialBroker.class, () -> broker);
		}).run(args.toArray(String[]::new));
	}

	/**
	 * The orchestrator, with its database in memory.
	 */
	static ConfigurableApplicationContext orchestrator(Map<String, String> settings) {
		List<String> args = new ArrayList<>(common(SdlcOrchestratorApplication.class));
		args.addAll(List.of(
				"--spring.datasource.url=jdbc:h2:mem:wire;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;"
						+ "DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1",
				"--spring.datasource.username=sa", "--spring.datasource.password=",
				"--sdlc.triage.use-model=false", "--sdlc.identity.client-id=" + ORCHESTRATOR_CLIENT,
				"--sdlc.identity.client-secret=secret",
				"--spring.autoconfigure.exclude=" + String.join(",", ACP_AUTO_CONFIGURATIONS)));
		settings.forEach((key, value) -> args.add("--" + key + "=" + value));
		return new SpringApplicationBuilder(SdlcOrchestratorApplication.class)
			.initializers(context -> context.getBeanFactory()
				.registerSingleton("wireTypeExcludeFilter", new OrchestratorScan()))
			.run(args.toArray(String[]::new));
	}

	static int port(ConfigurableApplicationContext context) {
		return Objects.requireNonNull(context.getEnvironment().getProperty("local.server.port", Integer.class));
	}

	static String url(ConfigurableApplicationContext context) {
		return "http://localhost:" + port(context);
	}

	private static List<String> common(Class<?> application) {
		return List.of("--spring.config.location=" + ownConfig(application), "--server.port=0",
				"--spring.main.banner-mode=off");
	}

	/**
	 * The {@code application.yaml} next to the application class: in its module's classes
	 * directory, or in its jar.
	 */
	private static String ownConfig(Class<?> application) {
		try {
			URL location = application.getProtectionDomain().getCodeSource().getLocation();
			Path path = Path.of(location.toURI());
			if (Files.isDirectory(path)) {
				return path.resolve("application.yaml").toUri().toString();
			}
			return "jar:" + path.toUri() + "!/application.yaml";
		}
		catch (URISyntaxException ex) {
			throw new IllegalStateException(ex);
		}
	}

	/**
	 * Keeps the orchestrator's component and properties scan out of the host's packages
	 * and this module's, which are below its own on this classpath.
	 */
	static final class OrchestratorScan extends TypeExcludeFilter {

		@Override
		public boolean match(MetadataReader reader, MetadataReaderFactory factory) throws IOException {
			String name = reader.getClassMetadata().getClassName();
			return name.startsWith("org.tanzu.sdlc.host.") || name.startsWith("org.tanzu.sdlc.wire.");
		}

		@Override
		public boolean equals(Object other) {
			return other instanceof OrchestratorScan;
		}

		@Override
		public int hashCode() {
			return OrchestratorScan.class.hashCode();
		}

	}

}
