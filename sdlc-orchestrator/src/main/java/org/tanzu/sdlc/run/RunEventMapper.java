package org.tanzu.sdlc.run;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.a2aproject.sdk.client.TaskUpdateEvent;
import org.a2aproject.sdk.spec.TaskStatusUpdateEvent;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.agent.a2a.progress.EncodedEvent;
import org.tanzu.agent.a2a.progress.ModelFrameCodec;
import org.tanzu.agent.a2a.progress.ProgressMessages;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.Finding;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.github.PullRequest;
import org.tanzu.sdlc.pipeline.AgentProfiled;
import org.tanzu.sdlc.pipeline.ApprovalDecision;
import org.tanzu.sdlc.pipeline.ApprovalPacket;
import org.tanzu.sdlc.pipeline.Candidate;
import org.tanzu.sdlc.pipeline.Change;
import org.tanzu.sdlc.pipeline.Decided;
import org.tanzu.sdlc.pipeline.Failures;
import org.tanzu.sdlc.pipeline.PipelineGraph;
import org.tanzu.sdlc.pipeline.PipelineOutcome;
import org.tanzu.sdlc.pipeline.Review;
import org.tanzu.sdlc.pipeline.Reviewed;
import org.tanzu.sdlc.pipeline.Round;
import org.tanzu.sdlc.pipeline.RunEnd;
import org.tanzu.sdlc.run.RunActivity.AgentPlan;
import org.tanzu.sdlc.run.RunActivity.Alert;
import org.tanzu.sdlc.run.RunActivity.AlertKind;
import org.tanzu.sdlc.run.RunActivity.StageCompleted;
import org.tanzu.sdlc.run.RunActivity.StageFailed;
import org.tanzu.sdlc.run.RunActivity.StageStarted;
import org.tanzu.sdlc.run.RunActivity.Text;
import org.tanzu.sdlc.run.RunActivity.ToolCall;
import org.tanzu.sdlc.run.RunActivity.Usage;
import org.tanzu.sdlc.ticket.Ticket;

import org.springframework.ai.agent.AgentEvent;
import org.springframework.ai.agent.a2a.client.A2AClientEvent.A2ATaskUpdateEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeCompletedEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeFailedEvent;
import org.springframework.ai.agent.graph.NodeEvent.NodeStartedEvent;
import org.springframework.ai.agent.model.ModelEvent.ModelFrameEvent;
import org.springframework.ai.chat.model.frame.ChatModelFrame.ReasoningDelta;
import org.springframework.ai.chat.model.frame.ChatModelFrame.TextDelta;

/**
 * Turns what a run does ({@code AgentRun#events()}, and how it ended) into what the UI is
 * told ({@link RunActivity}), alerts included. Stateless: everything it needs is in the
 * event, the values on the pipeline's edges carrying the run's state.
 *
 * <ul>
 * <li>{@link NodeStartedEvent}, {@link NodeCompletedEvent}, {@link NodeFailedEvent} of
 * the pipeline and of the reviews' branches → stage events, and the alerts their outputs
 * call for;</li>
 * <li>{@link ModelFrameEvent} text and reasoning deltas (triage's model) → text;</li>
 * <li>{@link A2ATaskUpdateEvent} progress messages of a host → text, tool calls, the
 * agent's plan, usage;</li>
 * <li>{@link AgentProfiled} → what the agent runs with.</li>
 * </ul>
 *
 * <p>
 * Who does what comes from the event's path: {@code triage/}, {@code coder/},
 * {@code reviews[security]/reviewer/}, {@code reviews[standards]/reviewer/},
 * {@code deployer/}.
 *
 * <p>
 * A host's ACP events are read from their wire format (version 1 of acp-spring's
 * {@code AcpHarnessAgentEventCodec}, which the host forwards) rather than decoded back
 * into ACP events: the orchestrator has no ACP classes, by design.
 */
public class RunEventMapper {

	// acp-spring's AcpHarnessAgentEventCodec, version 1
	static final String TOOL_CALL_STARTED = "acp.tool-call.started";

	static final String TOOL_CALL_UPDATED = "acp.tool-call.updated";

	static final String PLAN = "acp.plan";

	static final String USAGE = "acp.usage";

	/** A branch of the reviews node, as the first segment of a path: {@code reviews[security]}. */
	private static final Pattern BRANCH = Pattern.compile(Pattern.quote(PipelineGraph.REVIEWS) + "\\[([^]]+)]");

	private static final int SHORT_SHA = 7;

	/**
	 * What the UI is told of an event of a run.
	 */
	public List<RunActivity> map(AgentEvent event) {
		return switch (event) {
			case NodeStartedEvent started -> started(started);
			case NodeCompletedEvent completed -> completed(completed);
			case NodeFailedEvent failed -> failed(failed);
			case ModelFrameEvent(String path, TextDelta(String text)) -> text(actorOf(path), text, false);
			case ModelFrameEvent(String path, ReasoningDelta delta) ->
				text(actorOf(path), firstNonEmpty(delta.text(), delta.summary()), true);
			case A2ATaskUpdateEvent update -> progress(update);
			case AgentProfiled(String path, AgentProfile profile) ->
				List.of(new RunActivity.Profile(actorOf(path), profile));
			default -> List.of();
		};
	}

	/**
	 * What the UI is told when a run's execution ends.
	 * @param stage the stage the run was at
	 */
	public List<RunActivity> map(RunEnd end, @Nullable String stage) {
		return switch (end) {
			case RunEnd.AwaitingApproval(ApprovalPacket packet) -> List.of(awaitingApproval(packet));
			case RunEnd.Failed(FailureReason reason) -> List.of(new Alert(AlertKind.FAILED,
					(stage != null) ? Actor.ofNode(stage) : Actor.PIPELINE, reason.message(),
					details("code", reason.code(), "stage", stage)));
			case RunEnd.Completed completed -> List.of();
			case RunEnd.Cancelled cancelled -> List.of();
		};
	}

	/**
	 * The round of changes a node's input works on.
	 */
	static int iteration(@Nullable Object input) {
		return switch (input) {
			case Round round -> round.iteration();
			case Change change -> change.round().iteration();
			case Reviewed reviewed -> reviewed.change().round().iteration();
			case Candidate candidate -> candidate.reviewed().change().round().iteration();
			case Decided decided -> decided.change().round().iteration();
			case PipelineOutcome outcome -> outcome.iteration();
			case null, default -> 0;
		};
	}

	private List<RunActivity> started(NodeStartedEvent event) {
		Stage stage = Stage.of(event.path(), event.node());
		if (stage == null) {
			return List.of();
		}
		List<RunActivity> activities = new ArrayList<>();
		activities.add(new StageStarted(stage.name(), stage.actor(), iteration(event.input())));
		if (PipelineGraph.TRIAGE.equals(stage.name()) && event.input() instanceof Ticket ticket) {
			activities.add(new Alert(AlertKind.STARTED, Actor.TRIAGE, "Reading the ticket: " + ticket.title(),
					details("issueUrl", ticket.issueUrl())));
		}
		return activities;
	}

	private List<RunActivity> completed(NodeCompletedEvent event) {
		Stage stage = Stage.of(event.path(), event.node());
		if (stage == null) {
			return List.of();
		}
		return switch (event.output()) {
			case Plan plan -> List.of(completed(stage, plan.title(), details("steps", plan.steps())));
			case Change change -> implemented(stage, change);
			case Review review -> reviewed(stage, review.report());
			case Reviewed reviewed -> List.of(completed(stage, findings(reviewed.verdict().findings()),
					details("headSha", reviewed.verdict().headSha(), "blocking", reviewed.verdict().blocking())));
			case Candidate candidate -> deployed(stage, candidate);
			case Decided decided -> decided(stage, decided);
			case PipelineOutcome outcome -> concluded(stage, outcome);
			case null, default -> List.of(completed(stage, "", Map.of()));
		};
	}

	private List<RunActivity> failed(NodeFailedEvent event) {
		Stage stage = Stage.of(event.path(), event.node());
		// An interrupt (the approval) or a cancel stops the run without failing the stage
		if (stage == null || Failures.stopsTheRun(event.error())) {
			return List.of();
		}
		return List.of(new StageFailed(stage.name(), stage.actor(), Failures.reason(event.error())));
	}

	private List<RunActivity> implemented(Stage stage, Change change) {
		ChangeSummary summary = change.summary();
		List<RunActivity> activities = new ArrayList<>();
		activities.add(completed(stage, summary.summary(),
				details("headSha", summary.headSha(), "branch", summary.branch(), "files", summary.files())));
		int iteration = change.round().iteration();
		activities.add((iteration > 0)
				? new Alert(AlertKind.FIX_APPLIED, Actor.CODER,
						"Pushed " + shortSha(summary.headSha()) + " for round " + iteration,
						details("headSha", summary.headSha(), "iteration", iteration, "files", summary.files().size()))
				: new Alert(AlertKind.CHANGE_READY, Actor.CODER,
						"Pushed " + shortSha(summary.headSha()) + " for review",
						details("headSha", summary.headSha(), "branch", summary.branch(), "files",
								summary.files().size())));
		return activities;
	}

	/**
	 * The owner's decision, and the narrator's word on it: asking for changes or rejecting
	 * is announced; an approval is announced by the pull request it opens.
	 */
	private List<RunActivity> decided(Stage stage, Decided decided) {
		ApprovalDecision decision = decided.decision();
		StageCompleted done = completed(stage, decision.kind().name(), details("comment", decision.comment()));
		return switch (decision.kind()) {
			case APPROVED -> List.of(done);
			case CHANGES_REQUESTED -> List.of(done, new Alert(AlertKind.CHANGES_REQUESTED, Actor.PIPELINE,
					"Changes requested: " + decision.comment(), details("comment", decision.comment())));
			case REJECTED -> List.of(done, new Alert(AlertKind.REJECTED, Actor.PIPELINE,
					(decision.comment() != null) ? "Rejected: " + decision.comment() : "Rejected",
					details("comment", decision.comment())));
		};
	}

	private List<RunActivity> reviewed(Stage stage, ReviewReport report) {
		List<Finding> blocking = report.findings().stream().filter(Finding::blocking).toList();
		List<String> rules = report.findings()
			.stream()
			.map(Finding::rule)
			.filter(Objects::nonNull)
			.distinct()
			.toList();
		StageCompleted done = completed(stage, report.summary(),
				details("headSha", report.headSha(), "findings", report.findings()));
		Alert alert = blocking.isEmpty()
				? new Alert(AlertKind.ALL_CLEAR, stage.actor(),
						(report.findings().isEmpty()) ? "Nothing to flag in " + shortSha(report.headSha())
								: "Nothing blocking in " + shortSha(report.headSha()) + "; "
										+ findings(report.findings()),
						details("findings", report.findings().size(), "rules", rules))
				: new Alert(AlertKind.FINDING_RAISED, stage.actor(),
						findings(report.findings()) + " in " + shortSha(report.headSha()),
						details("findings", report.findings().size(), "blocking", blocking.size(), "rules", rules));
		return List.of(done, alert);
	}

	private List<RunActivity> deployed(Stage stage, Candidate candidate) {
		DeployResult deploy = candidate.deploy();
		FailureReason failure = candidate.deployFailure();
		if (deploy != null && deploy.deployed()) {
			return List.of(completed(stage, deploy.reason(), details("appName", deploy.appName(), "url", deploy.url())),
					new Alert(AlertKind.DEPLOY_SUCCEEDED, Actor.DEPLOYER, "Running at " + deploy.url(),
							details("url", deploy.url(), "appName", deploy.appName())));
		}
		String why = (deploy != null) ? deploy.reason() : "The deployer failed: " + Objects.requireNonNull(failure).message();
		return List.of(completed(stage, why, details("code", (failure != null) ? failure.code() : null)),
				new Alert(AlertKind.DEPLOY_SKIPPED, Actor.DEPLOYER, why,
						details("code", (failure != null) ? failure.code() : null)));
	}

	private List<RunActivity> concluded(Stage stage, PipelineOutcome outcome) {
		PullRequest pullRequest = outcome.pullRequest();
		List<RunActivity> activities = new ArrayList<>();
		activities.add(completed(stage, outcome.result().name(),
				details("pullRequest", (pullRequest != null) ? pullRequest.htmlUrl() : null)));
		if (PipelineGraph.OPEN_PULL_REQUEST.equals(stage.name()) && pullRequest != null) {
			activities.add(new Alert(AlertKind.PR_OPENED, Actor.PIPELINE,
					"Pull request #" + pullRequest.number() + " is open",
					details("url", pullRequest.htmlUrl(), "number", pullRequest.number(), "created",
							pullRequest.created())));
		}
		return activities;
	}

	private static Alert awaitingApproval(ApprovalPacket packet) {
		DeployResult deploy = packet.deploy();
		String url = (deploy != null && deploy.deployed()) ? deploy.url() : null;
		String message = "Ready for your decision: " + packet.plan().title()
				+ (packet.unresolved() ? " (blocking findings are still open)" : "");
		return new Alert(AlertKind.AWAITING_APPROVAL, Actor.PIPELINE, message, details("headSha",
				packet.change().headSha(), "unresolved", packet.unresolved(), "deployUrl", url));
	}

	private List<RunActivity> progress(A2ATaskUpdateEvent update) {
		TaskUpdateEvent source = update.source();
		if (!(source.getUpdateEvent() instanceof TaskStatusUpdateEvent status)) {
			return List.of();
		}
		Actor actor = actorOf(update.path());
		List<RunActivity> activities = new ArrayList<>();
		for (EncodedEvent event : ProgressMessages.read(status.status().message())) {
			Map<String, Object> data = event.data();
			switch (event.type()) {
				case ModelFrameCodec.TEXT_DELTA -> activities.addAll(text(actor, string(data, "text"), false));
				case ModelFrameCodec.REASONING_DELTA ->
					activities.addAll(text(actor, firstNonEmpty(string(data, "text"), string(data, "summary")), true));
				case TOOL_CALL_STARTED, TOOL_CALL_UPDATED -> {
					String id = string(data, "id");
					if (!id.isEmpty()) {
						activities.add(new ToolCall(actor, id, nullable(data, "title"), nullable(data, "kind"),
								nullable(data, "status")));
					}
				}
				case PLAN -> activities.add(new AgentPlan(actor, entries(data.get("entries"))));
				case USAGE -> activities.add(new Usage(actor, number(data, "contextUsed").longValue(),
						number(data, "contextSize").longValue(),
						(data.get("costAmount") instanceof Number cost) ? cost.doubleValue() : null,
						nullable(data, "costCurrency")));
				default -> {
					// mode changes, and types of later versions
				}
			}
		}
		return activities;
	}

	private static List<RunActivity> text(Actor actor, @Nullable String text, boolean reasoning) {
		return (text == null || text.isEmpty()) ? List.of() : List.of(new Text(actor, text, reasoning));
	}

	/**
	 * Who published an event, from its path.
	 */
	static Actor actorOf(String path) {
		int slash = path.indexOf('/');
		String first = (slash < 0) ? path : path.substring(0, slash);
		Matcher branch = BRANCH.matcher(first);
		if (branch.matches()) {
			return Actor.ofBranch(branch.group(1));
		}
		return switch (first) {
			case PipelineGraph.TRIAGE -> Actor.TRIAGE;
			case PipelineGraph.CODER -> Actor.CODER;
			case PipelineGraph.DEPLOYER -> Actor.DEPLOYER;
			default -> Actor.PIPELINE;
		};
	}

	private static StageCompleted completed(Stage stage, String summary, Map<String, Object> details) {
		return new StageCompleted(stage.name(), stage.actor(), summary, details);
	}

	private static String findings(List<Finding> findings) {
		if (findings.isEmpty()) {
			return "No findings";
		}
		long blocking = findings.stream().filter(Finding::blocking).count();
		return findings.size() + ((findings.size() == 1) ? " finding" : " findings")
				+ ((blocking > 0) ? ", " + blocking + " blocking" : "");
	}

	private static String shortSha(String sha) {
		return (sha.length() > SHORT_SHA) ? sha.substring(0, SHORT_SHA) : sha;
	}

	private static String firstNonEmpty(@Nullable String first, @Nullable String second) {
		return (first != null && !first.isEmpty()) ? first : Objects.requireNonNullElse(second, "");
	}

	/**
	 * Details from key/value pairs, leaving out absent values.
	 */
	static Map<String, Object> details(@Nullable Object... pairs) {
		Map<String, Object> details = new LinkedHashMap<>();
		for (int i = 0; i + 1 < pairs.length; i += 2) {
			Object value = pairs[i + 1];
			if (value != null) {
				details.put(String.valueOf(pairs[i]), value);
			}
		}
		return details;
	}

	private static List<AgentPlan.Entry> entries(@Nullable Object value) {
		List<AgentPlan.Entry> entries = new ArrayList<>();
		if (value instanceof List<?> list) {
			for (Object item : list) {
				if (item instanceof Map<?, ?> entry && entry.get("content") != null) {
					entries.add(new AgentPlan.Entry(entry.get("content").toString(), nullable(entry, "priority"),
							nullable(entry, "status")));
				}
			}
		}
		return entries;
	}

	private static String string(Map<?, ?> data, String key) {
		return Objects.toString(data.get(key), "");
	}

	private static @Nullable String nullable(Map<?, ?> data, String key) {
		Object value = data.get(key);
		return (value != null) ? value.toString() : null;
	}

	private static Number number(Map<?, ?> data, String key) {
		return (data.get(key) instanceof Number number) ? number : 0;
	}

	/**
	 * A stage as the UI sees it: a node of the pipeline, or a review (a branch of
	 * {@code reviews}, which is the stage, with the reviewer as its actor).
	 */
	private record Stage(String name, Actor actor) {

		static @Nullable Stage of(String path, String node) {
			if (path.isEmpty()) {
				return new Stage(node, Actor.ofNode(node));
			}
			int slash = path.indexOf('/');
			if (slash == path.length() - 1 && BRANCH.matcher(path.substring(0, slash)).matches()) {
				return new Stage(PipelineGraph.REVIEWS, Actor.ofBranch(node));
			}
			// a graph nested in a node: not one of the pipeline's
			return null;
		}

	}

}
