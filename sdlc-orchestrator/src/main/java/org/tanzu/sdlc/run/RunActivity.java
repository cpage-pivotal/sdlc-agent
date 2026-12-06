package org.tanzu.sdlc.run;

import java.util.List;
import java.util.Locale;
import java.util.Map;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonValue;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.pipeline.ApprovalDecision;

/**
 * What the UI is told of a run, one event at a time: the run's state, its stages, what
 * its agents say and do, and the alerts the run theater voices. Each is stored in the
 * run's event log, in order, and streamed as {@code {seq, type, at, data}}, where
 * {@code data} is the record's fields.
 *
 * <p>
 * Stages are the pipeline's nodes ({@code triage}, {@code implement}, {@code reviews},
 * {@code deploy}, {@code approve}, {@code openPullRequest}, {@code cleanup}); the two
 * reviews are the {@code reviews} stage's actors {@code security} and {@code standards}.
 */
public sealed interface RunActivity {

	/**
	 * The event's type, as streamed.
	 */
	String type();

	/**
	 * The run's state changed: sent whenever its status does, and at its end.
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	record Status(RunStatus status, @Nullable String stage, int iteration, @Nullable FailureReason failure,
			@Nullable String pullRequest, @Nullable String deployUrl) implements RunActivity {

		public static Status of(Run run) {
			return new Status(run.status(), run.stage(), run.iteration(), run.failure(), run.pullRequest(),
					run.deployUrl());
		}

		@Override
		public String type() {
			return "status";
		}

	}

	/**
	 * A stage, or one review, started.
	 *
	 * @param iteration the round of changes it works on, 0 for the first
	 */
	record StageStarted(String stage, Actor actor, int iteration) implements RunActivity {

		@Override
		public String type() {
			return "stage.started";
		}

	}

	/**
	 * A stage, or one review, completed.
	 *
	 * @param summary what came of it, in a line or a paragraph
	 * @param details what the UI may show besides (the commit, the findings, the URL)
	 */
	record StageCompleted(String stage, Actor actor, String summary, Map<String, Object> details)
			implements RunActivity {

		public StageCompleted {
			details = Map.copyOf(details);
		}

		@Override
		public String type() {
			return "stage.completed";
		}

	}

	/**
	 * A stage, or one review, failed.
	 */
	record StageFailed(String stage, Actor actor, FailureReason reason) implements RunActivity {

		@Override
		public String type() {
			return "stage.failed";
		}

	}

	/**
	 * The approver decided.
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	record Decision(ApprovalDecision.Kind kind, @Nullable String comment) implements RunActivity {

		@Override
		public String type() {
			return "decision";
		}

	}

	/**
	 * What an agent says (or thinks, when {@code reasoning}), as it streams: consecutive
	 * pieces of one actor arrive merged.
	 */
	record Text(Actor actor, String text, boolean reasoning) implements RunActivity {

		/**
		 * Whether the given text goes on from this one.
		 */
		boolean continuedBy(Text next) {
			return this.actor == next.actor && this.reasoning == next.reasoning;
		}

		Text append(Text next) {
			return new Text(this.actor, this.text + next.text, this.reasoning);
		}

		@Override
		public String type() {
			return "text";
		}

	}

	/**
	 * A tool call of an agent: announced ({@code pending}: it may be waiting for
	 * permission), running ({@code in_progress}), then {@code completed} or
	 * {@code failed}. Updates carry the id and the new status only.
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	record ToolCall(Actor actor, String id, @Nullable String title, @Nullable String kind, @Nullable String status)
			implements RunActivity {

		@Override
		public String type() {
			return "tool-call";
		}

	}

	/**
	 * An agent's own plan for its turn, whole each time it changes.
	 */
	record AgentPlan(Actor actor, List<Entry> entries) implements RunActivity {

		public AgentPlan {
			entries = List.copyOf(entries);
		}

		@Override
		public String type() {
			return "plan";
		}

		@JsonInclude(JsonInclude.Include.NON_NULL)
		public record Entry(String content, @Nullable String priority, @Nullable String status) {
		}

	}

	/**
	 * What an agent runs with (its runtime, model, mode, permissions, skills and MCP
	 * servers), as the pipeline calls it: sent each time, so the latest is what its
	 * current or last stage ran with.
	 */
	record Profile(Actor actor, AgentProfile profile) implements RunActivity {

		@Override
		public String type() {
			return "agent.profile";
		}

	}

	/**
	 * How much of its context window an agent has used, and what its turn cost so far.
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	record Usage(Actor actor, long contextUsed, long contextSize, @Nullable Double costAmount,
			@Nullable String costCurrency) implements RunActivity {

		@Override
		public String type() {
			return "usage";
		}

	}

	/**
	 * Something worth announcing: the run theater shows it, and the actor says it.
	 *
	 * @param message what happened, for people
	 * @param details what the UI may link or show (a URL, the rules broken, a code)
	 */
	record Alert(AlertKind alert, Actor actor, String message, Map<String, Object> details) implements RunActivity {

		public Alert {
			details = Map.copyOf(details);
		}

		@Override
		public String type() {
			return "alert";
		}

	}

	/**
	 * What an alert announces; each has its voice line per actor.
	 */
	enum AlertKind {

		/** Triage starts on the ticket. */
		STARTED,

		/** The coder pushed its first change, for the reviews. */
		CHANGE_READY,

		/** A review found what sends the change back. */
		FINDING_RAISED,

		/** A review found nothing that blocks. */
		ALL_CLEAR,

		/** The coder pushed a new round of changes. */
		FIX_APPLIED,

		/** The dev deployment is up. */
		DEPLOY_SUCCEEDED,

		/** No dev deployment: not deployable, or the deployer failed. */
		DEPLOY_SKIPPED,

		/** The run waits for its owner's decision. */
		AWAITING_APPROVAL,

		/** The owner asked for changes: back to the coder. */
		CHANGES_REQUESTED,

		/** The owner rejected the change: no pull request. */
		REJECTED,

		/** The pull request is open. */
		PR_OPENED,

		/** The run failed. */
		FAILED;

		@JsonValue
		public String id() {
			return name().toLowerCase(Locale.ROOT);
		}

	}

}
