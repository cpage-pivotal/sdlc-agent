package org.tanzu.sdlc.pipeline;

import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.github.GitHubException;
import org.tanzu.sdlc.identity.BrokerUnavailableException;
import org.tanzu.sdlc.identity.GrantRequiredException;
import org.tanzu.sdlc.identity.SignInRequiredException;

import org.springframework.ai.agent.InteractionRequiredException;

/**
 * Why a run, or one of its stages, failed, in the terms the UI acts on: a host's reason
 * (e.g. {@code capacity}, {@code user_delegation_required}), or the orchestrator's own.
 */
public final class Failures {

	/** A host that took longer than its timeout. */
	public static final String TIMEOUT = "timeout";

	private Failures() {
	}

	public static FailureReason reason(Throwable failure) {
		// The orchestrator's own reasons first: a cause below one of them may carry text
		// that reads as a reason too (the issuer's "[invalid_grant] ..." below a
		// SignInRequiredException), which isn't what the UI acts on.
		for (Throwable t = failure; t != null; t = (t.getCause() != t) ? t.getCause() : null) {
			String message = (t.getMessage() != null) ? t.getMessage() : "";
			if (t instanceof SignInRequiredException) {
				return new FailureReason(SignInRequiredException.CODE, message);
			}
			if (t instanceof GrantRequiredException) {
				return new FailureReason(GrantRequiredException.CODE, message);
			}
			if (t instanceof BrokerUnavailableException) {
				return new FailureReason(BrokerUnavailableException.CODE, message);
			}
			if (t instanceof GitHubException github) {
				return new FailureReason("github_" + github.status(), message);
			}
		}
		FailureReason given = FailureReason.from(failure).orElse(null);
		if (given != null) {
			return given;
		}
		for (Throwable t = failure; t != null; t = (t.getCause() != t) ? t.getCause() : null) {
			// A2ANativeRemoteAgent's own message when a call outlives its timeout
			if (t.getMessage() != null && t.getMessage().contains("did not end its task within")) {
				return new FailureReason(TIMEOUT, t.getMessage());
			}
		}
		return new FailureReason(FailureReason.INTERNAL, "The run failed unexpectedly; the orchestrator's log has why");
	}

	/**
	 * Whether a stage's exception stops the run rather than failing the stage: the run
	 * was cancelled, or it is waiting for someone.
	 */
	public static boolean stopsTheRun(Throwable failure) {
		if (Thread.currentThread().isInterrupted()) {
			return true;
		}
		for (Throwable t = failure; t != null; t = (t.getCause() != t) ? t.getCause() : null) {
			// RunCancellationException isn't public: matched by name
			if (t instanceof InterruptedException || t instanceof InteractionRequiredException
					|| "org.springframework.ai.agent.RunCancellationException".equals(t.getClass().getName())) {
				return true;
			}
		}
		return false;
	}

}
