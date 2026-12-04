package org.tanzu.sdlc.run;

import java.time.Instant;

/**
 * An event of a run's log, as stored and streamed.
 *
 * @param seq its place in the run's log, from 1: the stream's event id, which a client
 * that reconnects sends back as {@code Last-Event-ID}
 * @param type the {@link RunActivity#type()}
 * @param payload the activity's fields, as JSON
 * @param at when it was recorded
 */
public record StoredEvent(long seq, String type, String payload, Instant at) {

	/**
	 * The event as one JSON object, {@code {seq, type, at, data}}: what the stream sends.
	 */
	public String envelope() {
		// type is one of RunActivity's names and payload is JSON written by Jackson
		return "{\"seq\":" + this.seq + ",\"type\":\"" + this.type + "\",\"at\":\"" + this.at + "\",\"data\":"
				+ this.payload + "}";
	}

}
