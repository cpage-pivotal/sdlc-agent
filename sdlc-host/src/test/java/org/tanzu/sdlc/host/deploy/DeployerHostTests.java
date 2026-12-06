package org.tanzu.sdlc.host.deploy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

import org.a2aproject.sdk.spec.AgentCard;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.host.agents.RoleAgent;
import org.tanzu.sdlc.host.run.RunCleanup;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The deployer role: its agent, its cleanup, and the one-time bits URL that
 * cloud-foundry-mcp fetches without a bearer.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = { "sdlc.host.role=deployer",
		"sdlc.workspace.root=${java.io.tmpdir}/sdlc-host-deployer" })
class DeployerHostTests {

	@Autowired
	ApplicationContext context;

	@Autowired
	BitsTokens tokens;

	@LocalServerPort
	int port;

	@TempDir
	Path tmp;

	@Test
	void servesTheDeployerAndDeletesItsDevAppsOnRelease() {
		assertThat(this.context.getBean(RoleAgent.class).agent()).isInstanceOf(DeployerAgent.class);
		assertThat(this.context.getBean(AgentCard.class).name()).isEqualTo("sdlc-deployer");
		assertThat(this.context.getBeansOfType(RunCleanup.class).values()).hasAtLeastOneElementOfType(Teardown.class);
	}

	@Test
	void itsCardSaysWhatItsAgentsRunWith() {
		JsonNode card = new JsonMapper().readTree(get("/.well-known/agent-card.json").getBody());
		JsonNode extension = card.path("capabilities").path("extensions").path(0);
		assertThat(extension.path("uri").asString()).isEqualTo(AgentProfile.EXTENSION_URI);
		assertThat(extension.path("required").asBoolean()).isFalse();
		AgentProfile profile = new JsonMapper().convertValue(extension.path("params"), AgentProfile.class);
		assertThat(profile).isEqualTo(new AgentProfile("goose", "gpt-5.6-terra", null, AgentProfile.Permissions.APPROVE,
				List.of("cf-dev-deploy"), "https://github.com/cpage-pivotal/sdlc-standards@main",
				List.of("cloud-foundry")));
	}

	@Test
	void servesABuildForItsFetchesWithoutABearer() throws IOException {
		Path jar = Files.write(this.tmp.resolve("shop.jar"), new byte[] { 'P', 'K', 3, 4 });
		String token = this.tokens.issue(jar, Duration.ofMinutes(1), 2);

		ResponseEntity<byte[]> first = get("/bits/" + token);
		assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(first.getBody()).containsExactly('P', 'K', 3, 4);
		assertThat(first.getHeaders().getContentType()).hasToString("application/zip");

		assertThat(get("/bits/" + token).getStatusCode()).isEqualTo(HttpStatus.OK);
		assertThat(get("/bits/" + token).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
		assertThat(get("/bits/guess").getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
	}

	@Test
	void keepsEverythingElseBehindTheBearer() {
		assertThat(get("/runs/r").getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
	}

	private ResponseEntity<byte[]> get(String path) {
		return RestClient.create("http://localhost:" + this.port)
			.get()
			.uri(path)
			.retrieve()
			.onStatus(status -> true, (request, response) -> {
			})
			.toEntity(byte[].class);
	}

}
