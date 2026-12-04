package org.tanzu.sdlc.wire;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import com.agentclientprotocol.sdk.json.TypeRef;
import com.agentclientprotocol.sdk.spec.AcpClientTransport;
import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.jspecify.annotations.Nullable;
import org.springaicommunity.acp.harness.client.AcpHarnessClient;
import org.springaicommunity.acp.harness.client.AcpHarnessClientFactory;
import org.springaicommunity.acp.harness.config.AcpHarnessSettings;
import org.springaicommunity.acp.harness.runtime.AcpHarnessLaunchSpec;
import org.springaicommunity.acp.harness.runtime.AcpHarnessRuntime;
import org.springaicommunity.acp.harness.runtime.ToolNames;
import org.springaicommunity.acp.harness.test.ScriptedAcpAgent;
import org.tanzu.sdlc.host.agents.AgentConnector;
import reactor.core.publisher.Mono;

/**
 * The ACP agents of one host: every agent process a run's pool starts is a
 * {@link ScriptedAcpAgent}, built from the current script and recorded under its run.
 * Everything else between the host and the agent is real: the pool, the sessions, the
 * principal, the MCP proxy.
 *
 * <p>
 * A scripted agent can't touch files, so an agent that edits ({@link #editing}) has the
 * edit made in the run's clone as each prompt goes out to it, as a real agent's tool
 * call would before it answers.
 */
final class ScriptedAgents implements AgentConnector {

	private volatile Supplier<ScriptedAcpAgent> script;

	private volatile Consumer<Path> edit = workspace -> {
	};

	private final Map<String, List<ScriptedAcpAgent>> byRun = new ConcurrentHashMap<>();

	ScriptedAgents(Supplier<ScriptedAcpAgent> script) {
		this.script = script;
	}

	/**
	 * What the agents started from now on do.
	 */
	void script(Supplier<ScriptedAcpAgent> script) {
		this.script = script;
	}

	/**
	 * What every prompt changes in the clone the agent works in, before the agent answers.
	 */
	ScriptedAgents editing(Consumer<Path> edit) {
		this.edit = edit;
		return this;
	}

	@Override
	public AcpHarnessClient connect(AcpHarnessRuntime runtime, AcpHarnessSettings settings) {
		ScriptedAcpAgent agent = this.script.get();
		// A run's workspace is <volume>/runs/<runId>/repo
		String runId = settings.workspace().getParent().getFileName().toString();
		this.byRun.computeIfAbsent(runId, id -> new CopyOnWriteArrayList<>()).add(agent);
		Path workspace = settings.workspace();
		Consumer<Path> edit = this.edit;
		return AcpHarnessClientFactory.connect(new ScriptedRuntime(runtime.id()), settings,
				new EditingTransport(agent.transport(), () -> edit.accept(workspace)));
	}

	/**
	 * The agent processes the run's pool started on this host.
	 */
	List<ScriptedAcpAgent> of(String runId) {
		return List.copyOf(this.byRun.getOrDefault(runId, List.of()));
	}

	/**
	 * Every session the run's agents opened on this host.
	 */
	List<AcpSchema.NewSessionRequest> sessions(String runId) {
		return of(runId).stream().flatMap(agent -> agent.newSessions().stream()).toList();
	}

	/**
	 * Every prompt the run's agents were sent on this host, in the order of the agents.
	 */
	List<String> prompts(String runId) {
		return of(runId).stream().flatMap(agent -> agent.promptTexts().stream()).toList();
	}

	/**
	 * The client's side of a scripted agent's connection, which makes the agent's edit
	 * when a prompt is sent.
	 */
	private record EditingTransport(AcpClientTransport delegate, Runnable onPrompt) implements AcpClientTransport {

		@Override
		public Mono<Void> connect(
				Function<Mono<AcpSchema.JSONRPCMessage>, Mono<AcpSchema.JSONRPCMessage>> handler) {
			return this.delegate.connect(handler);
		}

		@Override
		public void setExceptionHandler(Consumer<Throwable> handler) {
			this.delegate.setExceptionHandler(handler);
		}

		@Override
		public Mono<Void> awaitTermination() {
			return this.delegate.awaitTermination();
		}

		@Override
		public void close() {
			this.delegate.close();
		}

		@Override
		public Mono<Void> closeGracefully() {
			return this.delegate.closeGracefully();
		}

		@Override
		public Mono<Void> sendMessage(AcpSchema.JSONRPCMessage message) {
			if (message instanceof AcpSchema.JSONRPCRequest request && "session/prompt".equals(request.method())) {
				this.onPrompt.run();
			}
			return this.delegate.sendMessage(message);
		}

		@Override
		public <T> T unmarshalFrom(Object data, TypeRef<T> type) {
			return this.delegate.unmarshalFrom(data, type);
		}

		@Override
		public <T> T unmarshalParams(Object params, TypeRef<T> type) {
			return this.delegate.unmarshalParams(params, type);
		}

		@Override
		public List<Integer> protocolVersions() {
			return this.delegate.protocolVersions();
		}

	}

	/**
	 * A runtime whose agent is already running, under the real runtime's id.
	 */
	private record ScriptedRuntime(String id) implements AcpHarnessRuntime {

		@Override
		public AcpHarnessLaunchSpec launch(AcpHarnessSettings settings) {
			throw new UnsupportedOperationException("The scripted agent is already running");
		}

		@Override
		public @Nullable String toolNameOf(AcpSchema.@Nullable ToolCallUpdate toolCall) {
			return ToolNames.fromRawInput(toolCall);
		}

	}

}
