package org.tanzu.agent.a2a;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import io.spring.streamsource.Source;
import org.a2aproject.sdk.client.http.A2ACardResolver;
import org.a2aproject.sdk.grpc.utils.JSONRPCUtils;
import org.a2aproject.sdk.grpc.utils.ProtoUtils;
import org.a2aproject.sdk.spec.A2AMethods;
import org.a2aproject.sdk.spec.AgentCard;
import org.a2aproject.sdk.spec.Task;
import org.a2aproject.sdk.spec.TaskQueryParams;
import org.a2aproject.sdk.spec.TaskState;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.a2aproject.sdk.server.tasks.TaskStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.ScriptedAgent.Probe;
import org.tanzu.agent.a2a.ScriptedAgent.Reply;
import org.tanzu.agent.a2a.ScriptedAgent.Request;
import org.tanzu.agent.a2a.ScriptedAgent.StepEvent;
import org.tanzu.agent.a2a.client.BearerForwarding;
import org.tanzu.agent.a2a.client.DataPartOutput;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.progress.EventCodec;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.agent.a2a.progress.ProgressMessages;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.AgentRun;
import org.springframework.ai.agent.RunEvent.RunCompletedEvent;
import org.springframework.ai.agent.RunEvent.RunInterruptedEvent;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.a2a.client.A2AClientEvent;
import org.springframework.ai.agent.a2a.client.A2AClientEvent.A2ATaskUpdateEvent;
import org.springframework.ai.agent.a2a.client.A2ARemoteAgent;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.InMemoryCheckpointStore;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

/**
 * The bridge on the wire: Spring AI Agent's {@code A2ARemoteAgent}, with the bridge's
 * client pieces, calling a real A2A server on a random port, which runs a scripted agent
 * behind {@code ConvertingAgent} and the bridge's executor.
 */
@SpringBootTest(classes = BridgeTestApplication.class, webEnvironment = WebEnvironment.RANDOM_PORT)
class A2aBridgeWireTests {

	private static final JsonMapper json = new JsonMapper();

	private static final EventCodec codec = EventCodec.of(new ModelFrameCodec(), new ScriptedAgent.StepCodec());

	@LocalServerPort
	int port;

	@Autowired
	TaskStore taskStore;

	private AgentCard card;

	private final InMemoryCheckpointStore clientCheckpoints = new InMemoryCheckpointStore();

	@BeforeEach
	void fetchCard() throws Exception {
		this.card = A2ACardResolver.builder().baseUrl(baseUrl()).build().getAgentCard();
	}

	@Test
	void servesTheCardWithoutCredentialsAndWithTheAddressItWasReachedAt() {
		assertThat(this.card.name()).isEqualTo("scripted");
		assertThat(this.card.capabilities().streaming()).isTrue();
		assertThat(this.card.supportedInterfaces()).singleElement()
			.satisfies(i -> assertThat(i.url()).isEqualTo(baseUrl() + "/a2a"));
	}

	@Test
	void streamsATypedRoundTripWithTheCallerAndTheRunsProgress() {
		String text = unique("echo");
		Outcome outcome = run(remote("token-alice"), new Request("echo", text), streaming());

		assertThat(outcome.failure()).isNull();
		assertThat(outcome.reply()).isEqualTo(new Reply(text, "alice", true));

		List<AgentEvent> progress = outcome.progress();
		// The three deltas were sent as one; the complete frame wasn't forwarded
		assertThat(progress).filteredOn(ModelFrameEvent.class::isInstance)
			.singleElement()
			.satisfies(e -> assertThat(((ModelFrameEvent) e).frame()).isEqualTo(new TextDelta("Hello world")));
		assertThat(progress).filteredOn(StepEvent.class::isInstance)
			.singleElement()
			.satisfies(e -> assertThat(((StepEvent) e).step()).isEqualTo("cloned"));

		// The progress reached the client, and was left out of the task's history
		Task task = this.taskStore.get(probe(text).runId);
		assertThat(task.status().state()).isEqualTo(TaskState.TASK_STATE_COMPLETED);
		assertThat(task.history()).noneMatch(ProgressMessages::isProgress);
	}

	@Test
	void answersABlockingCallWithTheSameCallerAndAStreamingModel() {
		String text = unique("echo");
		Outcome outcome = run(remote("token-alice"), new Request("echo", text), blocking());

		assertThat(outcome.failure()).isNull();
		assertThat(outcome.reply()).isEqualTo(new Reply(text, "alice", true));
		assertThat(outcome.events()).noneMatch(A2ATaskUpdateEvent.class::isInstance);
	}

	@Test
	void answersABlockingCallWhoseTaskOutlivesTheSdksFiveSecondWait() {
		String text = unique("slow");
		Outcome outcome = run(remote("token-alice"), new Request("slow", text), blocking());

		assertThat(outcome.failure()).isNull();
		assertThat(outcome.reply()).isEqualTo(new Reply(text, "alice", true));
	}

	@Test
	void interruptsWhenTheAgentAsksAndResumesTheSameTaskWithTheAnswer() {
		String text = unique("ask");
		Agent<Request, Reply> remote = remote("token-alice");
		RunIdentification id = streaming();

		Outcome asked = run(remote, new Request("ask", text), id);
		assertThat(asked.events()).filteredOn(RunInterruptedEvent.class::isInstance)
			.singleElement()
			.satisfies(e -> assertThat(((RunInterruptedEvent) e).payload()).isEqualTo("What is your name?"));
		String taskId = probe(text).runId;
		assertThat(this.taskStore.get(taskId).status().state()).isEqualTo(TaskState.TASK_STATE_INPUT_REQUIRED);

		Outcome resumed = resume(remote, id, "Ada");
		assertThat(resumed.failure()).isNull();
		assertThat(resumed.reply()).isEqualTo(new Reply(text + ": hello Ada", "alice", true));
		assertThat(this.taskStore.get(taskId).status().state()).isEqualTo(TaskState.TASK_STATE_COMPLETED);
	}

	@Test
	void cancellingTheClientsRunCancelsTheTaskAndTheServersRun() throws Exception {
		String text = unique("block");
		Agent<Request, Reply> remote = remote("token-alice");
		AgentRun<Reply> run = remote.run(new Request("block", text), streaming(), true);
		CompletableFuture<Outcome> outcome = CompletableFuture.supplyAsync(() -> drain(run));

		Probe probe = probe(text);
		assertThat(probe.started.await(10, TimeUnit.SECONDS)).isTrue();
		run.cancel();

		assertThat(probe.interrupted.await(10, TimeUnit.SECONDS)).isTrue();
		await().atMost(Duration.ofSeconds(10))
			.untilAsserted(() -> assertThat(this.taskStore.get(probe.runId).status().state())
				.isEqualTo(TaskState.TASK_STATE_CANCELED));
		assertThat(outcome.get(10, TimeUnit.SECONDS).reply()).isNull();
		run.close();
	}

	@Test
	void refusesACallWithoutAValidBearerBeforeTheAgentRuns() {
		String text = unique("echo");
		Agent<Request, Reply> remote = remote("not-a-token", Duration.ofSeconds(2));

		long start = System.nanoTime();
		Outcome blocked = run(remote, new Request("echo", text), blocking());
		assertThat(blocked.failure()).hasStackTraceContaining("Authentication failed");
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));

		// A streamed call's HTTP error fails the run at once too, not when its timeout
		// expires (fixed in Spring AI Agent 0.8.1)
		start = System.nanoTime();
		Outcome streamed = run(remote, new Request("echo", text), streaming());
		assertThat(streamed.failure()).hasStackTraceContaining("Authentication failed");
		assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));

		assertThat(ScriptedAgent.probes).doesNotContainKey(text);
	}

	@Test
	void keepsATaskFromCallersOtherThanItsOwner() throws Exception {
		String text = unique("echo");
		run(remote("token-alice"), new Request("echo", text), streaming());
		String taskId = probe(text).runId;

		JsonNode bob = getTask(taskId, "token-bob");
		assertThat(bob.path("error").path("code").asInt()).isEqualTo(-32001);

		JsonNode alice = getTask(taskId, "token-alice");
		assertThat(alice.path("error").isMissingNode()).isTrue();
		assertThat(alice.path("result").path("id").asString()).isEqualTo(taskId);
	}

	@Test
	void failsTheTaskWithTheReasonTheAgentGave() {
		Outcome outcome = run(remote("token-alice"), new Request("fail", unique("fail")), streaming());

		FailureReason expected = new FailureReason("capacity", "No space left on the volume");
		assertThat(FailureReason.from(outcome.failure())).contains(expected);
		assertThat(outcome.events()).filteredOn(A2ATaskUpdateEvent.class::isInstance)
			.map(e -> ((A2ATaskUpdateEvent) e).source().getUpdateEvent())
			.filteredOn(TaskStatusUpdateEvent.class::isInstance)
			.map(u -> ((TaskStatusUpdateEvent) u).status())
			.filteredOn(s -> s.state() == TaskState.TASK_STATE_FAILED)
			.singleElement()
			.satisfies(status -> assertThat(FailureReason.from(status.message())).contains(expected));
	}

	@Test
	void failsTheTaskAsInternalWithoutTheExceptionsMessage() {
		Outcome outcome = run(remote("token-alice"), new Request("boom", unique("boom")), streaming());

		assertThat(FailureReason.from(outcome.failure())).hasValueSatisfying(reason -> {
			assertThat(reason.code()).isEqualTo(FailureReason.INTERNAL);
			assertThat(reason.message()).doesNotContain("secret");
		});
	}

	@Test
	void runsTwoTasksOfOneContextAtTheSameTime() throws Exception {
		String session = unique("pipeline-run");
		String first = unique("rendezvous");
		String second = unique("rendezvous");
		CompletableFuture<Outcome> a = CompletableFuture.supplyAsync(() -> run(remote("token-alice"),
				new Request("rendezvous", first), new RunIdentification(session, unique("security"))));
		CompletableFuture<Outcome> b = CompletableFuture.supplyAsync(() -> run(remote("token-alice"),
				new Request("rendezvous", second), new RunIdentification(session, unique("style"))));

		assertThat(a.get(20, TimeUnit.SECONDS).reply()).isEqualTo(new Reply(first, "alice", true));
		assertThat(b.get(20, TimeUnit.SECONDS).reply()).isEqualTo(new Reply(second, "alice", true));
		assertThat(probe(first).sessionId).isEqualTo(session).isEqualTo(probe(second).sessionId);
		assertThat(probe(first).runId).isNotEqualTo(probe(second).runId);
	}

	@Test
	void answersMalformedRequestsWithJsonRpcErrors() throws Exception {
		assertThat(post("{not json", "token-alice").path("error").path("code").asInt()).isEqualTo(-32700);
		assertThat(post("{\"jsonrpc\":\"2.0\",\"id\":7,\"method\":\"NoSuchMethod\",\"params\":{}}", "token-alice")
			.path("error")
			.path("code")
			.asInt()).isEqualTo(-32601);
	}

	// The remote node, as the orchestrator builds one per run for the run's owner
	private Agent<Request, Reply> remote(String token) {
		return remote(token, Duration.ofSeconds(20));
	}

	private Agent<Request, Reply> remote(String token, Duration timeout) {
		return A2ARemoteAgent.builder(this.card)
			.inputType(Request.class)
			.outputConverter(Reply.class, DataPartOutput.of(Reply.class))
			.configureClient(BearerForwarding.of(() -> token))
			.timeout(timeout)
			.enable(new CheckpointFeature(this.clientCheckpoints))
			.build();
	}

	private static Outcome run(Agent<Request, Reply> agent, Request request, RunIdentification id) {
		return drain(agent.run(request, id, isStreaming(id)));
	}

	private static Outcome resume(Agent<Request, Reply> agent, RunIdentification id, String answer) {
		return drain(agent.resumeRun(id, answer, isStreaming(id)));
	}

	// A run has a single consumer: the output is read from its events
	private static Outcome drain(AgentRun<Reply> run) {
		List<AgentEvent> events = new ArrayList<>();
		try (run) {
			Source<AgentEvent> source = run.events();
			Reply reply = null;
			while (source.receiveNext()) {
				AgentEvent event = source.next();
				events.add(event);
				if (event instanceof RunCompletedEvent completed && completed.runId().equals(run.getRunId())) {
					reply = (Reply) completed.output();
				}
			}
			return new Outcome(events, reply, null);
		}
		catch (Exception ex) {
			return new Outcome(events, null, ex);
		}
	}

	private JsonNode getTask(String taskId, String token) throws Exception {
		String body = JSONRPCUtils.toJsonRPCRequest("1", A2AMethods.GET_TASK_METHOD,
				ProtoUtils.ToProto.getTaskRequest(TaskQueryParams.builder().id(taskId).build()));
		return post(body, token);
	}

	private JsonNode post(String body, String token) {
		String response = RestClient.create(baseUrl())
			.post()
			.uri("/a2a")
			.contentType(MediaType.APPLICATION_JSON)
			.header("Authorization", "Bearer " + token)
			.header("A2A-Version", "1.0")
			.body(body)
			.retrieve()
			.body(String.class);
		return json.readTree(response);
	}

	private String baseUrl() {
		return "http://localhost:" + this.port;
	}

	private static Probe probe(String text) {
		await().atMost(Duration.ofSeconds(10)).until(() -> ScriptedAgent.probes.containsKey(text));
		return ScriptedAgent.probes.get(text);
	}

	private static String unique(String prefix) {
		return prefix + "-" + UUID.randomUUID();
	}

	// Streaming is chosen per run; the session marks which, so a resume uses the same
	private static RunIdentification streaming() {
		return new RunIdentification(unique("streaming"), unique("run"));
	}

	private static RunIdentification blocking() {
		return new RunIdentification(unique("blocking"), unique("run"));
	}

	private static boolean isStreaming(RunIdentification id) {
		return !id.sessionId().startsWith("blocking");
	}

	record Outcome(List<AgentEvent> events, Reply reply, Throwable failure) {

		List<AgentEvent> progress() {
			return this.events.stream()
				.filter(A2AClientEvent.class::isInstance)
				.flatMap(e -> ProgressMessages.decode((A2AClientEvent) e, codec).stream())
				.toList();
		}

	}

}
