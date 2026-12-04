package org.tanzu.sdlc.run;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * How runs are recorded and streamed.
 *
 * @param textFlush how long an agent's text gathers before it is written as one event
 * @param keepAlive how often a quiet stream sends a comment, so that proxies keep it open
 * @param streamBuffer how many events a client's stream may fall behind before it ends
 * (the client replays the rest when it reconnects)
 * @param listLimit how many of a user's runs the list shows
 */
@ConfigurationProperties("sdlc.runs")
public record RunProperties(@DefaultValue("250ms") Duration textFlush, @DefaultValue("15s") Duration keepAlive,
		@DefaultValue("10000") int streamBuffer, @DefaultValue("50") int listLimit) {

	public RunProperties {
		if (textFlush.isNegative() || textFlush.isZero() || keepAlive.isNegative() || keepAlive.isZero()) {
			throw new IllegalArgumentException("sdlc.runs.text-flush and keep-alive must be positive");
		}
		if (streamBuffer < 1 || listLimit < 1) {
			throw new IllegalArgumentException("sdlc.runs.stream-buffer and list-limit must be positive");
		}
	}

}
