package org.tanzu.agent.a2a;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import org.tanzu.agent.a2a.progress.EventCodec;

import org.springframework.ai.agent.AbstractAgent;
import org.springframework.ai.agent.AbstractAgentBuilder;
import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.AttributeKey;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.ResumeState;
import org.springframework.ai.agent.chatclient.TurnHook;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.agent.serialization.SerializableStorage.Key;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextComplete;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;
import org.springframework.core.ParameterizedTypeReference;

/**
 * An agent with typed input and output whose behaviour the request picks, standing in
 * for a host's role agent.
 */
class ScriptedAgent extends AbstractAgent<ScriptedAgent.Request, ScriptedAgent.Reply> {

	/** The caller's name, resolved by the server's {@code A2aCallers}. */
	static final AttributeKey<String> CALLER = AttributeKey.of("caller", String.class);

	private static final Key<String> NAME_ASKED_FOR = Key.of("asked", String.class);

	/** What the agent saw of each run, by the text of its request. */
	static final Map<String, Probe> probes = new ConcurrentHashMap<>();

	static final CyclicBarrier rendezvous = new CyclicBarrier(2);

	ScriptedAgent(Builder builder) {
		super(builder, ParameterizedTypeReference.forType(Request.class),
				ParameterizedTypeReference.forType(Reply.class));
	}

	static Builder builder() {
		return new Builder().name("scripted");
	}

	@Override
	protected Reply execute(Request request, ExecutionContext context) {
		Probe probe = probes.computeIfAbsent(request.text(), k -> new Probe());
		probe.runId = context.getRunId().runId();
		probe.sessionId = context.getRunId().sessionId();
		probe.started.countDown();
		String caller = context.getAttribute(CALLER);
		return switch (request.action()) {
			case "echo" -> {
				for (String delta : new String[] { "Hel", "lo ", "world" }) {
					context.getPipeline().publish(new ModelFrameEvent(context.getPath(), new TextDelta(delta)));
				}
				context.getPipeline().publish(new ModelFrameEvent(context.getPath(), new TextComplete("Hello world")));
				context.getPipeline().publish(new StepEvent(context.getPath(), "cloned"));
				yield new Reply(request.text(), caller, context.isModelStreaming());
			}
			case "ask" -> {
				context.getStorage().set(NAME_ASKED_FOR, request.text());
				context.getPipeline().invokeHooks(TurnHook.class, h -> h.onTurnProgress(context.getPath(), context));
				throw new InteractionRequiredException("What is your name?", context.getRunId(), context.getPath());
			}
			case "fail" -> throw new TaskFailedException("capacity", "No space left on the volume");
			case "boom" -> throw new IllegalStateException("secret detail");
			case "block" -> {
				try {
					Thread.sleep(Long.MAX_VALUE);
					yield new Reply("never", caller, false);
				}
				catch (InterruptedException ex) {
					probe.interrupted.countDown();
					Thread.currentThread().interrupt();
					throw new IllegalStateException("interrupted", ex);
				}
			}
			case "slow" -> {
				sleep(6_000);
				yield new Reply(request.text(), caller, context.isModelStreaming());
			}
			case "rendezvous" -> {
				try {
					rendezvous.await(10, TimeUnit.SECONDS);
				}
				catch (InterruptedException | BrokenBarrierException | TimeoutException ex) {
					throw new IllegalStateException("The other run never came", ex);
				}
				yield new Reply(request.text(), caller, context.isModelStreaming());
			}
			default -> throw new IllegalArgumentException(request.action());
		};
	}

	@Override
	protected Reply resume(ExecutionContext context) {
		context.restoreResumeState(ResumeState.class);
		String name = context.consumeResumeValue(ParameterizedTypeReference.forType(String.class));
		String asked = context.getStorage().get(NAME_ASKED_FOR);
		return new Reply(asked + ": hello " + name, context.getAttribute(CALLER), context.isModelStreaming());
	}

	private static void sleep(long millis) {
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException(ex);
		}
	}

	record Request(String action, String text) {
	}

	record Reply(String text, String caller, boolean streaming) {
	}

	static final class Probe {

		volatile String runId;

		volatile String sessionId;

		final CountDownLatch started = new CountDownLatch(1);

		final CountDownLatch interrupted = new CountDownLatch(1);

	}

	/** An agent's own progress event, forwarded by {@link StepCodec}. */
	record StepEvent(String path, String step) implements AgentEvent {
	}

	static final class StepCodec implements EventCodec {

		@Override
		public Optional<EncodedEvent> encode(AgentEvent event) {
			return (event instanceof StepEvent(String path, String step))
					? Optional.of(new EncodedEvent("test.step", path, Map.of("step", step))) : Optional.empty();
		}

		@Override
		public Optional<AgentEvent> decode(EncodedEvent event, String path) {
			return "test.step".equals(event.type())
					? Optional.of(new StepEvent(path, (String) event.data().get("step"))) : Optional.empty();
		}

	}

	static final class Builder extends AbstractAgentBuilder<Builder> {

		ScriptedAgent build() {
			return new ScriptedAgent(this);
		}

	}

}
