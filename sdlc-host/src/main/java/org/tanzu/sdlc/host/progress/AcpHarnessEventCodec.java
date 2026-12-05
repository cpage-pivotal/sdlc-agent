package org.tanzu.sdlc.host.progress;

import java.util.Optional;

import org.springaicommunity.acp.harness.agent.AcpHarnessAgentEvent;
import org.springaicommunity.acp.harness.agent.AcpHarnessAgentEventCodec;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import org.tanzu.agent.a2a.progress.EventCodec;

import org.springframework.ai.agent.AgentEvent;

/**
 * The bridge's {@link EventCodec} for an {@link AcpHarnessAgentEvent}: what the UI shows
 * of an agent at work besides its text. The encoding is acp-spring's
 * {@link AcpHarnessAgentEventCodec} (version {@value AcpHarnessAgentEventCodec#VERSION},
 * the {@code acp.*} types); this class only moves it in and out of an
 * {@link EncodedEvent}, whose path is the server's.
 */
public final class AcpHarnessEventCodec implements EventCodec {

	private final AcpHarnessAgentEventCodec codec = new AcpHarnessAgentEventCodec();

	@Override
	public Optional<EncodedEvent> encode(AgentEvent event) {
		if (!(event instanceof AcpHarnessAgentEvent acp)) {
			return Optional.empty();
		}
		return Optional.ofNullable(this.codec.encode(acp))
			.map(encoded -> new EncodedEvent(encoded.type(), acp.path(), encoded.data()));
	}

	@Override
	public Optional<AgentEvent> decode(EncodedEvent event, String path) {
		return Optional.ofNullable(this.codec.decode(event.type(), event.data(), path));
	}

}
