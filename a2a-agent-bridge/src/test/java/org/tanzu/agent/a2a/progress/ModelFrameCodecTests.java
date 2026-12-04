package org.tanzu.agent.a2a.progress;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.a2aproject.sdk.spec.Message;
import org.a2aproject.sdk.spec.TextPart;
import org.junit.jupiter.api.Test;

import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame.ReasoningDelta;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextComplete;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;

import static org.assertj.core.api.Assertions.assertThat;

class ModelFrameCodecTests {

	private final ModelFrameCodec codec = new ModelFrameCodec();

	@Test
	void encodesDeltasAndLeavesCompleteFramesOut() {
		assertThat(this.codec.encode(new ModelFrameEvent("coder", new TextDelta("Hi"))))
			.contains(new EncodedEvent(ModelFrameCodec.TEXT_DELTA, "coder", Map.of("text", "Hi")));
		assertThat(this.codec.encode(new ModelFrameEvent("coder", new ReasoningDelta("think", null))))
			.contains(new EncodedEvent(ModelFrameCodec.REASONING_DELTA, "coder",
					Map.of("text", "think", "summary", "")));
		assertThat(this.codec.encode(new ModelFrameEvent("coder", new TextComplete("Hi")))).isEmpty();
	}

	@Test
	void mergesConsecutiveDeltasOfOnePathOnly() {
		EncodedEvent hel = text("coder", "Hel");
		assertThat(this.codec.coalesce(hel, text("coder", "lo"))).contains(text("coder", "Hello"));
		assertThat(this.codec.coalesce(hel, text("reviewer", "lo"))).isEmpty();
		assertThat(this.codec.coalesce(hel, new EncodedEvent(ModelFrameCodec.REASONING_DELTA, "coder", Map.of())))
			.isEmpty();
	}

	@Test
	void roundTripsThroughAProgressMessageUnderTheClientsPath() {
		EventCodec combined = EventCodec.of(this.codec);
		Message message = Message.builder()
			.role(Message.Role.ROLE_AGENT)
			.parts(ProgressMessages.parts(List.of(text("delegate", "Hello"))))
			.metadata(ProgressMessages.metadata())
			.build();

		List<EncodedEvent> read = ProgressMessages.read(message);
		assertThat(read).containsExactly(text("delegate", "Hello"));
		Optional<AgentEvent> decoded = combined.decode(read.get(0), "pipeline/implement");
		assertThat(decoded).contains(new ModelFrameEvent("pipeline/implement", new TextDelta("Hello")));
	}

	@Test
	void readsNothingFromAMessageThatIsNotProgress() {
		Message question = Message.builder()
			.role(Message.Role.ROLE_AGENT)
			.parts(new TextPart("What is your name?"))
			.build();
		assertThat(ProgressMessages.isProgress(question)).isFalse();
		assertThat(ProgressMessages.read(question)).isEmpty();
	}

	private static EncodedEvent text(String path, String text) {
		return new EncodedEvent(ModelFrameCodec.TEXT_DELTA, path, Map.of("text", text));
	}

}
