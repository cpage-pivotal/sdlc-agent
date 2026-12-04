package org.tanzu.agent.a2a.progress;

import java.util.Map;

import org.springframework.util.Assert;

/**
 * An {@code AgentEvent} in the form it travels in: one data part of a {@code working}
 * status update.
 *
 * @param type what the event is, which picks the codec that decodes it (e.g.
 * {@code model.text-delta})
 * @param path the path of the context that published the event, on the server
 * @param data the event's own fields, as JSON values
 */
public record EncodedEvent(String type, String path, Map<String, Object> data) {

	public EncodedEvent {
		Assert.hasText(type, "type must not be empty");
		Assert.notNull(path, "path must not be null");
		data = Map.copyOf(data);
	}

}
