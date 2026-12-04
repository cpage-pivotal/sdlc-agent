package org.tanzu.agent.a2a.failure;

import org.a2aproject.sdk.spec.Message;
import org.junit.jupiter.api.Test;

import org.springframework.ai.agent.RunException;
import org.springframework.ai.agent.RunIdentification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

class FailureReasonTests {

	private final FailureReason reason = new FailureReason("user_delegation_required",
			"Grant github at https://broker/grants");

	@Test
	void travelsInTheFailedStatusMessage() {
		Message message = Message.builder()
			.role(Message.Role.ROLE_AGENT)
			.parts(this.reason.parts())
			.metadata(FailureReason.metadata())
			.build();
		assertThat(FailureReason.from(message)).contains(this.reason);
	}

	@Test
	void isReadBackFromTheTextARunFailedWith() {
		// What A2ANativeRemoteAgent throws for a failed task: the status text as a message
		Throwable failure = new RunException(RunIdentification.random(), new IllegalStateException(this.reason.text()));
		assertThat(FailureReason.from(failure)).contains(this.reason);
		assertThat(FailureReason.from(new IllegalStateException("plain failure"))).isEmpty();
	}

	@Test
	void takesOnlyLowerCaseCodes() {
		assertThatIllegalArgumentException().isThrownBy(() -> new FailureReason("Not A Code", "x"));
	}

}
