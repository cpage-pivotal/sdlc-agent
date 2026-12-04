package org.tanzu.sdlc.pipeline;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiFunction;

import org.springframework.ai.agent.AbstractAgent;
import org.springframework.ai.agent.AbstractAgentBuilder;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.core.ParameterizedTypeReference;

/**
 * An in-process agent standing in for a host's: it records what it was sent, and under
 * which A2A context (the session id) a remote call would have carried it.
 */
public final class Scripted<I, O> extends AbstractAgent<I, O> {

	public final List<I> requests = new CopyOnWriteArrayList<>();

	public final List<String> sessions = new CopyOnWriteArrayList<>();

	private volatile BiFunction<I, ExecutionContext, O> behaviour;

	public Scripted(String name, Class<I> input, Class<O> output, BiFunction<I, ExecutionContext, O> behaviour) {
		super(new Builder().name(name), ParameterizedTypeReference.forType(input),
				ParameterizedTypeReference.forType(output));
		this.behaviour = behaviour;
	}

	public void behave(BiFunction<I, ExecutionContext, O> behaviour) {
		this.behaviour = behaviour;
	}

	@Override
	protected O execute(I input, ExecutionContext context) {
		this.requests.add(input);
		this.sessions.add(context.getRunId().sessionId());
		return this.behaviour.apply(input, context);
	}

	static final class Builder extends AbstractAgentBuilder<Builder> {

	}

}
