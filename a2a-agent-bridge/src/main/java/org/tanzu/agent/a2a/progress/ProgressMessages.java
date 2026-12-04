package org.tanzu.agent.a2a.progress;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.a2aproject.sdk.client.TaskUpdateEvent;
import org.a2aproject.sdk.spec.DataPart;
import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.Part;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.jspecify.annotations.Nullable;

import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.a2a.client.A2AClientEvent;
import org.springframework.ai.agent.a2a.client.A2AClientEvent.A2ATaskUpdateEvent;

/**
 * The wire format of forwarded progress: the message of a {@code working} status update,
 * marked in its metadata, with one data part per event
 * ({@code {"type": ..., "path": ..., "data": {...}}}).
 *
 * <p>
 * The server writes it ({@code ProgressForwardingExecutor}); the client reads it from
 * the {@link A2ATaskUpdateEvent}s its remote agent publishes on the run, with
 * {@link #decode(A2AClientEvent, EventCodec)}.
 */
public final class ProgressMessages {

	/**
	 * The metadata key marking a status message as progress, whose value is the format's
	 * version.
	 */
	public static final String METADATA_KEY = "org.tanzu.agent.a2a/progress";

	/** The version of the format. */
	public static final int VERSION = 1;

	private ProgressMessages() {
	}

	/**
	 * The metadata of a progress message.
	 */
	public static Map<String, Object> metadata() {
		return Map.of(METADATA_KEY, VERSION);
	}

	/**
	 * The parts of a progress message carrying the given events.
	 */
	public static List<Part<?>> parts(List<EncodedEvent> events) {
		return events.stream()
			.<Part<?>>map(e -> new DataPart(Map.of("type", e.type(), "path", e.path(), "data", e.data())))
			.toList();
	}

	/**
	 * Whether the message is progress, as opposed to a message the agent meant for its
	 * caller (a question, a failure).
	 */
	public static boolean isProgress(@Nullable Message message) {
		return message != null && message.metadata() != null && message.metadata().containsKey(METADATA_KEY);
	}

	/**
	 * The events of a progress message, or none if the message isn't one.
	 */
	public static List<EncodedEvent> read(@Nullable Message message) {
		if (message == null || !isProgress(message)) {
			return List.of();
		}
		List<EncodedEvent> events = new ArrayList<>();
		for (Part<?> part : message.parts()) {
			if (part instanceof DataPart(Object data, var metadata) && data instanceof Map<?, ?> map
					&& map.get("type") instanceof String type) {
				events.add(new EncodedEvent(type, Objects.toString(map.get("path"), ""), fields(map.get("data"))));
			}
		}
		return events;
	}

	/**
	 * The progress events a client event carries, decoded with the given codec and
	 * published under the client event's path. Anything else (task snapshots, artifact
	 * updates, status messages that aren't progress, events no codec knows) yields
	 * nothing.
	 */
	public static List<AgentEvent> decode(A2AClientEvent event, EventCodec codec) {
		if (!(event instanceof A2ATaskUpdateEvent(String path, TaskUpdateEvent source))
				|| !(source.getUpdateEvent() instanceof TaskStatusUpdateEvent status)) {
			return List.of();
		}
		return read(status.status().message()).stream()
			.flatMap(encoded -> codec.decode(encoded, path).stream())
			.toList();
	}

	@SuppressWarnings("unchecked")
	private static Map<String, Object> fields(@Nullable Object data) {
		if (!(data instanceof Map<?, ?> map)) {
			return Map.of();
		}
		Map<String, Object> fields = new HashMap<>();
		((Map<String, Object>) map).forEach((k, v) -> {
			if (v != null) {
				fields.put(k, v);
			}
		});
		return fields;
	}

}
