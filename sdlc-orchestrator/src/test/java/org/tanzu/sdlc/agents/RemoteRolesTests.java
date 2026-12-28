package org.tanzu.sdlc.agents;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import com.google.protobuf.util.JsonFormat;
import org.a2aproject.sdk.grpc.utils.ProtoUtils;
import org.a2aproject.sdk.spec.AgentCapabilities;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.AgentExtension;
import org.a2aproject.sdk.spec.AgentInterface;
import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.ImplementRequest;
import org.tanzu.sdlc.contract.Role;
import org.tanzu.sdlc.identity.TestIdentity;

import org.springframework.ai.agent.Agent;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withNoContent;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class RemoteRolesTests {

	private final Map<URI, AgentCard> cards = new ConcurrentHashMap<>();

	private final RestClient.Builder rest = RestClient.builder();

	private final MockRestServiceServer server = MockRestServiceServer.bindTo(this.rest).build();

	@Test
	void reachesASingleInstanceHostAtItsUrl() {
		RemoteRoles roles = roles(1);

		assertThat(roles.instance(Role.CODER, "abc123def456")).isZero();
		assertThat(roles.baseUrl(Role.CODER, "abc123def456"))
			.isEqualTo(URI.create("http://sdlc-coder.apps.internal:8080"));
	}

	@Test
	void pinsEachRunToOneInstanceOfAScaledHost() {
		RemoteRoles roles = roles(3);

		for (String runId : List.of("abc123def456", "zzz999yyy888", "q1w2e3r4t5y6")) {
			int instance = roles.instance(Role.CODER, runId);
			assertThat(instance).isBetween(0, 2).isEqualTo(roles.instance(Role.CODER, runId));
			assertThat(roles.baseUrl(Role.CODER, runId))
				.isEqualTo(URI.create("http://" + instance + ".sdlc-coder.apps.internal:8080"));
		}
		// The other hosts have one instance
		assertThat(roles.baseUrl(Role.REVIEWER, "abc123def456"))
			.isEqualTo(URI.create("http://sdlc-reviewer.apps.internal:8080"));
	}

	@Test
	void callsTheHostAtItsConfiguredAddressWhereverItsCardPoints() {
		URI coder = URI.create("http://sdlc-coder.apps.internal:8080");
		this.cards.put(coder, card("sdlc-coder", "https://elsewhere.example.com:9999/a2a"));
		RemoteRoles roles = roles(1);

		AgentCard pinned = roles.card(Role.CODER, coder);

		assertThat(pinned.name()).isEqualTo("sdlc-coder");
		assertThat(pinned.supportedInterfaces()).singleElement()
			.satisfies(i -> assertThat(i.url()).isEqualTo("http://sdlc-coder.apps.internal:8080/a2a"));
		Agent<ImplementRequest, ChangeSummary> agent = roles.forRun("abc123def456", "alice").coder();
		assertThat(agent.getName()).isEqualTo("sdlc-coder");
	}

	@Test
	void keepsWhatEachHostsCardSaysItsAgentsRunWith() {
		this.cards.put(URI.create("http://sdlc-coder.apps.internal:8080"),
				withProfile(card("sdlc-coder", "/a2a"), Map.of("runtime", "opencode", "model", "nvidia/Qwen3.8-Flash",
						"permissions", "APPROVE", "skills", List.of(), "mcpServers", List.of())));
		this.cards.put(URI.create("http://sdlc-reviewer.apps.internal:8080"), card("sdlc-reviewer", "/a2a"));
		RunAgents run = roles(1).forRun("abc123def456", "alice");

		assertThat(run.profile(Role.CODER)).isNull();
		run.coder();
		run.reviewer();

		assertThat(run.profile(Role.CODER)).isEqualTo(new AgentProfile("opencode", "nvidia/Qwen3.8-Flash", null,
				AgentProfile.Permissions.APPROVE, List.of(), null, List.of()));
		assertThat(run.profile(Role.REVIEWER)).isNull();
		assertThat(run.profile(Role.DEPLOYER)).isNull();
	}

	@Test
	void ignoresAProfileItCantRead() {
		AgentCard card = withProfile(card("sdlc-coder", "/a2a"), Map.of("model", "no runtime"));

		assertThat(RemoteRoles.profile(card)).isNull();
	}

	@Test
	void failsAStageAtOnceWhenItsHostIsDown() {
		RemoteRoles roles = roles(1);

		assertThatExceptionOfType(TaskFailedException.class)
			.isThrownBy(() -> roles.forRun("abc123def456", "alice").reviewer())
			.satisfies(ex -> {
				assertThat(ex.reason().code()).isEqualTo(RemoteRoles.HOST_UNAVAILABLE);
				assertThat(FailureReason.from(ex)).contains(ex.reason());
				assertThat(ex.reason().message()).contains("sdlc-reviewer", "connection refused");
			});
	}

	@Test
	void releasesTheRunOnEveryHostAsItsOwnerEvenIfOneFails() {
		expectRelease("http://sdlc-coder.apps.internal:8080", withNoContent());
		expectRelease("http://sdlc-reviewer.apps.internal:8080", withStatus(HttpStatus.SERVICE_UNAVAILABLE));
		expectRelease("http://sdlc-deployer.apps.internal:8080", withNoContent());

		boolean released = roles(1).forRun("abc123def456", "alice").release("my demo");

		assertThat(released).isFalse();
		this.server.verify();
	}

	@Test
	void readsTheCardAHostServes() throws Exception {
		AgentCard card = card("sdlc-reviewer", "http://sdlc-reviewer.apps.internal:8080/a2a");

		AgentCard read = HttpCardSource.parse(JsonFormat.printer().print(ProtoUtils.ToProto.agentCard(card)));

		assertThat(read.name()).isEqualTo("sdlc-reviewer");
		assertThat(read.capabilities().streaming()).isTrue();
		assertThat(read.supportedInterfaces()).singleElement()
			.satisfies(i -> assertThat(i.protocolBinding()).isEqualTo("JSONRPC"));
	}

	@Test
	void readsTheProfileOnTheCardAHostServes() throws Exception {
		AgentCard card = withProfile(card("sdlc-deployer", "/a2a"),
				Map.of("runtime", "goose", "model", "Qwen/Qwen3.8-27B-FP8", "permissions", "APPROVE", "skills",
						List.of("cf-dev-deploy"), "skillsFrom", "https://github.com/acme/standards@main", "mcpServers",
						List.of("cloud-foundry")));

		AgentCard read = HttpCardSource.parse(JsonFormat.printer().print(ProtoUtils.ToProto.agentCard(card)));

		assertThat(RemoteRoles.profile(read)).isEqualTo(new AgentProfile("goose", "Qwen/Qwen3.8-27B-FP8", null,
				AgentProfile.Permissions.APPROVE, List.of("cf-dev-deploy"), "https://github.com/acme/standards@main",
				List.of("cloud-foundry")));
	}

	private static AgentCard withProfile(AgentCard card, Map<String, Object> params) {
		return AgentCard.builder(card)
			.capabilities(AgentCapabilities.builder()
				.streaming(true)
				.extensions(List.of(AgentExtension.builder()
					.uri(AgentProfile.EXTENSION_URI)
					.description("What its agents run with")
					.params(params)
					.build()))
				.build())
			.build();
	}

	@Test
	void asksTheRolesHostAndStopsAsTheRunsOwner() {
		this.server.expect(requestTo("http://sdlc-reviewer.apps.internal:8080/runs/abc123def456/questions"))
			.andExpect(method(HttpMethod.POST))
			.andExpect(header("Authorization", "Bearer token-alice"))
			.andExpect(jsonPath("$.agent").value("standards-reviewer"))
			.andExpect(jsonPath("$.earlier[0].answer").value("A constructor"))
			.andRespond(withSuccess("{\"outcome\": \"ANSWERED\", \"text\": \"Line 12\"}", MediaType.APPLICATION_JSON));
		this.server.expect(requestTo("http://sdlc-reviewer.apps.internal:8080/runs/abc123def456/questions/q1"))
			.andExpect(method(HttpMethod.DELETE))
			.andExpect(header("Authorization", "Bearer token-alice"))
			.andRespond(withNoContent());
		RunAgents run = roles(1).forRun("abc123def456", "alice");

		AgentAnswer answer = run.ask(Role.REVIEWER, new AgentQuestion("q1", "standards-reviewer", "Where?",
				List.of(new AgentQuestion.Exchange("What?", "A constructor")), null));
		run.stopQuestion(Role.REVIEWER, "q1");

		assertThat(answer).isEqualTo(new AgentAnswer(AgentAnswer.Outcome.ANSWERED, "Line 12"));
		this.server.verify();
	}

	private void expectRelease(String host, org.springframework.test.web.client.ResponseCreator response) {
		this.server.expect(requestTo(host + "/runs/abc123def456?repo=my%20demo"))
			.andExpect(method(HttpMethod.DELETE))
			.andExpect(header("Authorization", "Bearer token-alice"))
			.andRespond(response);
	}

	private RemoteRoles roles(int coderInstances) {
		HostsProperties hosts = new HostsProperties(host("sdlc-coder", coderInstances), host("sdlc-reviewer", 1),
				host("sdlc-deployer", 1), Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1));
		CardSource cards = base -> {
			AgentCard card = this.cards.get(base);
			if (card == null) {
				throw new IllegalStateException("connection refused");
			}
			return card;
		};
		return new RemoteRoles(hosts, TestIdentity.tokensOf("alice", "token-alice"), cards, this.rest.build(),
				this.rest.build());
	}

	private static HostsProperties.Host host(String name, int instances) {
		return new HostsProperties.Host(URI.create("http://" + name + ".apps.internal:8080"), Duration.ofMinutes(40),
				instances);
	}

	private static AgentCard card(String name, String url) {
		return AgentCard.builder()
			.name(name)
			.description("A host")
			.version("0.1.0")
			.capabilities(AgentCapabilities.builder().streaming(true).build())
			.defaultInputModes(List.of("application/json"))
			.defaultOutputModes(List.of("application/json"))
			.skills(List.of())
			.supportedInterfaces(List.of(new AgentInterface("JSONRPC", url)))
			.build();
	}

}
