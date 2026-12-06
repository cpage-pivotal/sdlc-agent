package org.tanzu.sdlc.pipeline;

import org.junit.jupiter.api.Test;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.failure.TaskFailedException;
import org.tanzu.sdlc.identity.SignInRequiredException;

import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Why a run failed, in the codes the UI acts on.
 */
class FailuresTests {

	@Test
	void aRefusedRefreshAsksTheOwnerToSignInWhateverTheIssuerSaid() {
		OAuth2AuthorizationException refused = new OAuth2AuthorizationException(
				new OAuth2Error("invalid_grant", "Maximum allowed refresh token reuse exceeded", null));
		// As the A2A client's interceptor fails a call: the bearer supplier's exception, wrapped
		RuntimeException call = new RuntimeException("The call failed",
				new SignInRequiredException("Your session has ended: sign in again", refused));

		assertThat(refused.getMessage()).startsWith("[invalid_grant]");
		assertThat(Failures.reason(call))
			.isEqualTo(new FailureReason(SignInRequiredException.CODE, "Your session has ended: sign in again"));
	}

	@Test
	void aHostsReasonIsTheHosts() {
		FailureReason capacity = new FailureReason("capacity", "Too many runs");

		assertThat(Failures.reason(new RuntimeException(new TaskFailedException(capacity, null)))).isEqualTo(capacity);
		assertThat(Failures.reason(new RuntimeException("[review_rules_not_loaded] No rules")).code())
			.isEqualTo("review_rules_not_loaded");
	}

	@Test
	void anythingElseIsInternal() {
		assertThat(Failures.reason(new IllegalStateException("boom")).code()).isEqualTo(FailureReason.INTERNAL);
	}

}
