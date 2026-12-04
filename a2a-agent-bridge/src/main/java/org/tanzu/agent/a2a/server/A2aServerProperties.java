package org.tanzu.agent.a2a.server;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * The A2A server of an application that declares an agent.
 *
 * @param path the path of the JSON-RPC endpoint
 * @param streamTimeout how long a streamed call ({@code SendStreamingMessage},
 * {@code SubscribeToTask}) may stay open: longer than the longest task
 * @param blockingTimeout how long a blocking {@code SendMessage} waits for its task to
 * end. The SDK waits 5 seconds and then answers with the task as it is, still
 * {@code working}, which a client that doesn't stream would wait on forever.
 * @param taskRetention how long an ended task can still be read
 */
@ConfigurationProperties("a2a.server")
public record A2aServerProperties(@DefaultValue("/a2a") String path, @DefaultValue("1h") Duration streamTimeout,
		@DefaultValue("30m") Duration blockingTimeout, @DefaultValue("1h") Duration taskRetention) {

}
