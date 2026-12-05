package org.tanzu.sdlc.host.progress;

import java.util.List;
import java.util.Map;

import com.agentclientprotocol.sdk.spec.AcpSchema;
import org.junit.jupiter.api.Test;
import org.springaicommunity.acp.harness.agent.AcpHarnessAgentEvent;
import org.springaicommunity.acp.harness.agent.AcpHarnessAgentEventCodec;
import org.springaicommunity.acp.harness.event.AcpHarnessEvent;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.AgentEvent;

import static org.assertj.core.api.Assertions.assertThat;

class AcpHarnessEventCodecTests {

	private final AcpHarnessEventCodec codec = new AcpHarnessEventCodec();

	private final JsonMapper json = new JsonMapper();

	@Test
	void roundTripsWhatTheUiShowsThroughJson() {
		List<AcpHarnessEvent> events = List.of(
				new AcpHarnessEvent.ToolCallStarted("call-1", "Run the tests", AcpSchema.ToolKind.EXECUTE),
				new AcpHarnessEvent.ToolCallStarted("call-2", null, null, AcpSchema.ToolCallStatus.IN_PROGRESS),
				new AcpHarnessEvent.ToolCallUpdated("call-1", AcpSchema.ToolCallStatus.COMPLETED, null),
				new AcpHarnessEvent.ToolCallUpdated("call-2", null, null),
				new AcpHarnessEvent.PlanUpdated(List.of(
						new AcpSchema.PlanEntry("Add the endpoint", AcpSchema.PlanEntryPriority.HIGH,
								AcpSchema.PlanEntryStatus.COMPLETED),
						new AcpSchema.PlanEntry("Test it", AcpSchema.PlanEntryPriority.MEDIUM,
								AcpSchema.PlanEntryStatus.PENDING))),
				new AcpHarnessEvent.UsageUpdated(1200, 200000, 0.42, "USD"),
				new AcpHarnessEvent.UsageUpdated(10, 0, null, null), new AcpHarnessEvent.ModeChanged("plan"));

		for (AcpHarnessEvent event : events) {
			AcpHarnessAgentEvent original = new AcpHarnessAgentEvent("delegate/coder", "goose", event);
			EncodedEvent encoded = this.codec.encode(original).orElseThrow();
			assertThat(encoded.data()).containsEntry("v", AcpHarnessAgentEventCodec.VERSION).containsEntry("runtime", "goose");

			// As the data part travels: JSON, read back as plain maps and numbers
			Map<String, Object> data = this.json.readValue(this.json.writeValueAsString(encoded.data()),
					new TypeReference<Map<String, Object>>() {
					});
			AgentEvent decoded = this.codec.decode(new EncodedEvent(encoded.type(), encoded.path(), data), "implement")
				.orElseThrow();
			assertThat(decoded).isEqualTo(new AcpHarnessAgentEvent("implement", "goose", event));
		}
	}

	@Test
	void leavesOutTextAndTheTurnsEndWhichTravelOtherwise() {
		for (AcpHarnessEvent event : List.of(new AcpHarnessEvent.Text("hi"), new AcpHarnessEvent.Thought("hmm"),
				new AcpHarnessEvent.Completed(AcpSchema.StopReason.END_TURN),
				new AcpHarnessEvent.ConfigChanged(List.of()))) {
			assertThat(this.codec.encode(new AcpHarnessAgentEvent("p", "goose", event))).isEmpty();
		}
	}

	@Test
	void decodesOnlyItsOwnTypes() {
		assertThat(this.codec.decode(new EncodedEvent("model.text-delta", "p", Map.of("text", "x")), "p")).isEmpty();
	}

}
