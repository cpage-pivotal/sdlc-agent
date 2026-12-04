package org.tanzu.agent.a2a.progress;

import java.util.List;
import java.util.Optional;

import org.springframework.ai.agent.AgentEvent;

/**
 * Turns the progress events of a run into JSON on the server, and back on the client.
 * The server forwards each event a codec encodes as a data part of a {@code working}
 * status update; the client decodes the data parts of those updates.
 *
 * <p>
 * A codec handles the event types it knows and answers empty for the others, so codecs
 * combine with {@link #of(EventCodec...)}: the first that answers wins.
 */
public interface EventCodec {

	/**
	 * Encode an event of the run, or answer empty if it isn't forwarded.
	 */
	Optional<EncodedEvent> encode(AgentEvent event);

	/**
	 * Decode an event this codec encoded, or answer empty if its type isn't one of this
	 * codec's.
	 * @param event the event as received
	 * @param path the path of the decoded event: the client's own, typically the remote
	 * agent's node (the server's path stays in {@link EncodedEvent#path()})
	 */
	Optional<AgentEvent> decode(EncodedEvent event, String path);

	/**
	 * Merge an event into the one buffered before it, when both can travel as one (text
	 * deltas, typically), or answer empty to keep both.
	 */
	default Optional<EncodedEvent> coalesce(EncodedEvent previous, EncodedEvent next) {
		return Optional.empty();
	}

	/**
	 * A codec combining the given ones, in order.
	 */
	static EventCodec of(EventCodec... codecs) {
		List<EventCodec> all = List.of(codecs);
		return new EventCodec() {

			@Override
			public Optional<EncodedEvent> encode(AgentEvent event) {
				return all.stream().flatMap(c -> c.encode(event).stream()).findFirst();
			}

			@Override
			public Optional<AgentEvent> decode(EncodedEvent event, String path) {
				return all.stream().flatMap(c -> c.decode(event, path).stream()).findFirst();
			}

			@Override
			public Optional<EncodedEvent> coalesce(EncodedEvent previous, EncodedEvent next) {
				return all.stream().flatMap(c -> c.coalesce(previous, next).stream()).findFirst();
			}

		};
	}

}
