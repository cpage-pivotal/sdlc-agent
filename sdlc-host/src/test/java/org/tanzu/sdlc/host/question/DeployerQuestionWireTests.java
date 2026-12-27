package org.tanzu.sdlc.host.question;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.test.ScriptedAcpAgent;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentAnswer.Outcome;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.Repo;
import org.tanzu.sdlc.host.TestHosts;
import org.tanzu.sdlc.host.agents.AgentConnector;
import org.tanzu.sdlc.host.run.HostRuns;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The deployer asked about the Cloud Foundry environment before it has deployed anything.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT, properties = { "sdlc.host.role=deployer",
		"vcap.application.organization_name=acme", "vcap.application.space_name=dev" })
class DeployerQuestionWireTests {

	private static final Path tmp = tempDirectory();

	static final List<ScriptedAcpAgent> agents = TestHosts.recorder();

	@TestBean
	AgentConnector agentConnector;

	@TestBean
	JwtDecoder jwtDecoder;

	@Autowired
	HostRuns runs;

	@LocalServerPort
	int port;

	@DynamicPropertySource
	static void workspace(DynamicPropertyRegistry registry) {
		registry.add("sdlc.workspace.root", () -> tmp.resolve("volume").toString());
	}

	static AgentConnector agentConnector() {
		return TestHosts.scripted(() -> ScriptedAcpAgent.builder()
			.sessionOperations("fork", "delete", "close")
			.select("mode", "mode", "auto", "auto", "approve")
			.toolCall("cloud-foundry: applicationsList")
			.reply("Three apps are running.")
			.build(), agents);
	}

	static JwtDecoder jwtDecoder() {
		return TestHosts.jwtDecoder();
	}

	@Test
	void answersInASessionOfItsOwnThatIsGoneAfterwards() {
		String runId = "run-" + UUID.randomUUID();
		AgentQuestion question = new AgentQuestion("q1", "deployer", "Which apps are running?", List.of(),
				new Repo("acme/shop", "https://github.com/acme/shop.git", "main"));

		AgentAnswer answer = RestClient.create("http://localhost:" + this.port)
			.post()
			.uri("/runs/{run}/questions", runId)
			.headers(headers -> headers.setBearerAuth("token-alice"))
			.body(question)
			.retrieve()
			.body(AgentAnswer.class);

		assertThat(answer).isEqualTo(new AgentAnswer(Outcome.ANSWERED, "Three apps are running."));
		assertThat(agents).singleElement().satisfies(agent -> {
			assertThat(agent.forked()).isEmpty();
			assertThat(agent.storedSessions()).isEmpty();
			assertThat(agent.promptTexts()).singleElement()
				.asString()
				.contains("Which apps are running?", "`applicationsList`", "dev-shop-run-", "S.A.N.T.A.",
						"`dev` in the org `acme`")
				.doesNotContain("`deleteApplication`,");
		});
		// The run stays open for the deployment to come, without an agent of its own yet
		assertThat(this.runs.find(runId)).hasValueSatisfying(run -> assertThat(run.pool()).isNull());
	}

	private static Path tempDirectory() {
		try {
			return Files.createTempDirectory("sdlc-host-deployer-question");
		}
		catch (IOException ex) {
			throw new IllegalStateException(ex);
		}
	}

}
