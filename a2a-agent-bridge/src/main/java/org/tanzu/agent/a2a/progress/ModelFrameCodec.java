package org.tanzu.agent.a2a.progress;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame.ReasoningDelta;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;

/**
 * Forwards what a model streams: text and reasoning deltas, merged while they wait for
 * the next status update.
 *
 * <p>
 * Complete frames are not forwarded. The server always runs its agent with model
 * streaming, so the deltas already carried their text, and forwarding the complete frame
 * as well would send everything twice.
 */
public final class ModelFrameCodec implements EventCodec {

	/** A {@link TextDelta}: {@code {"text": ...}}. */
	public static final String TEXT_DELTA = "model.text-delta";

	/** A {@link ReasoningDelta}: {@code {"text": ..., "summary": ...}}. */
	public static final String REASONING_DELTA = "model.reasoning-delta";

	@Override
	public Optional<EncodedEvent> encode(AgentEvent event) {
		if (event instanceof ModelFrameEvent(String path, TextDelta(String text))) {
			return Optional.of(new EncodedEvent(TEXT_DELTA, path, Map.of("text", text)));
		}
		if (event instanceof ModelFrameEvent(String path, ReasoningDelta delta)) {
			return Optional.of(new EncodedEvent(REASONING_DELTA, path, reasoning(delta.text(), delta.summary())));
		}
		return Optional.empty();
	}

	@Override
	public Optional<AgentEvent> decode(EncodedEvent event, String path) {
		return switch (event.type()) {
			case TEXT_DELTA -> Optional.of(new ModelFrameEvent(path, new TextDelta(text(event, "text"))));
			case REASONING_DELTA ->
				Optional.of(new ModelFrameEvent(path, new ReasoningDelta(text(event, "text"), text(event, "summary"))));
			default -> Optional.empty();
		};
	}

	@Override
	public Optional<EncodedEvent> coalesce(EncodedEvent previous, EncodedEvent next) {
		if (!previous.type().equals(next.type()) || !previous.path().equals(next.path())) {
			return Optional.empty();
		}
		return switch (next.type()) {
			case TEXT_DELTA -> Optional.of(new EncodedEvent(TEXT_DELTA, next.path(),
					Map.of("text", text(previous, "text") + text(next, "text"))));
			case REASONING_DELTA -> Optional.of(new EncodedEvent(REASONING_DELTA, next.path(),
					reasoning(text(previous, "text") + text(next, "text"),
							text(previous, "summary") + text(next, "summary"))));
			default -> Optional.empty();
		};
	}

	private static Map<String, Object> reasoning(String text, String summary) {
		Map<String, Object> data = new HashMap<>();
		data.put("text", Objects.requireNonNullElse(text, ""));
		data.put("summary", Objects.requireNonNullElse(summary, ""));
		return data;
	}

	private static String text(EncodedEvent event, String field) {
		return Objects.toString(event.data().get(field), "");
	}

}
