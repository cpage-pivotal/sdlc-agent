package org.tanzu.sdlc.pipeline;

import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.contract.AgentProfile;
import org.tanzu.sdlc.contract.ChangeSummary;
import org.tanzu.sdlc.contract.DeployRequest;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.contract.Plan;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.ReviewReport;
import org.tanzu.sdlc.contract.Role;
import org.tanzu.sdlc.contract.RunBranch;
import org.tanzu.sdlc.github.PullRequest;
import org.tanzu.sdlc.github.PullRequestDraft;
import org.tanzu.sdlc.pipeline.ApprovalDecision.Kind;
import org.tanzu.sdlc.ticket.Ticket;
import org.tanzu.sdlc.triage.Triage;

import org.springframework.ai.agent.Agent;
import org.springframework.ai.agent.ExecutionContext;
import org.springframework.ai.agent.ExecutionContextPropagation;
import org.springframework.ai.agent.InteractionRequiredException;
import org.springframework.ai.agent.SelectionPolicy;
import org.springframework.ai.agent.checkpoint.CheckpointFeature;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.ai.agent.graph.GraphAgent;
import org.springframework.ai.agent.graph.GraphWalker;
import org.springframework.ai.agent.graph.builtins.AgentNodes;
import org.springframework.ai.graph.Graph;
import org.springframework.ai.graph.Node;
import org.springframework.core.ParameterizedTypeReference;

/**
 * The pipeline, as a Spring AI Agent graph, built for each run: its remote nodes call
 * that run's agents ({@link RunAgents}), which act as the run's owner.
 *
 * <pre>
 * triage           Ticket → Plan (a chat model, or the ticket as written)
 *  → implement     Round → Change (sdlc-coder: commits and pushes sdlc/&lt;runId&gt;)
 *  → reviews       Change → Reviewed (sdlc-reviewer, security and standards at once)
 *     ↺ implement  while a finding blocks, at most max-review-rounds times (the blocking findings)
 *  → deploy        Reviewed → Candidate (sdlc-deployer; a failure is shown, not fatal)
 *  → approve       Candidate → Decided (interrupts the run with the ApprovalPacket)
 *     → openPullRequest   approved: GitHub, as the user → PipelineOutcome
 *     ↺ implement         changes requested (the approver's comment)
 *     → cleanup           rejected
 *  → cleanup       every host releases the run; the deployer deletes the dev app; a
 *                  rejected run's branch is deleted
 * </pre>
 *
 * <p>
 * The values on the edges carry the run's state (the plan, the round, the change, the
 * reviews, the deployment), so each node's output is all the next one needs, and all a
 * checkpoint needs to go on after it. The {@link CheckpointFeature} saves one after every
 * node, in the {@link CheckpointStore}; a run stopped for approval, or one that failed,
 * goes on from its last.
 *
 * <p>
 * Before each agent works, the node publishes what it runs with ({@link AgentProfiled}),
 * so that every run records the runtime, model, skills and MCP servers its agents had.
 *
 * <p>
 * The remote agents run as subagents with {@code ISOLATED} conversations: the A2A client
 * records every status message of a task (forwarded progress included) in its
 * conversation, which would otherwise end up in the pipeline's, and in every checkpoint.
 */
public class PipelineGraph {

	public static final String TRIAGE = "triage";

	public static final String IMPLEMENT = "implement";

	public static final String REVIEWS = "reviews";

	public static final String DEPLOY = "deploy";

	public static final String APPROVE = "approve";

	public static final String OPEN_PULL_REQUEST = "openPullRequest";

	public static final String CLEANUP = "cleanup";

	/** The coder's subagent, under {@value #IMPLEMENT}: its events' paths start {@code coder/}. */
	public static final String CODER = "coder";

	/** A reviewer's subagent, under a branch of {@value #REVIEWS}: {@code reviews[security]/reviewer/}. */
	public static final String REVIEWER = "reviewer";

	/** The deployer's subagent, under {@value #DEPLOY}: its events' paths start {@code deployer/}. */
	public static final String DEPLOYER = "deployer";

	/** The name of a review's branch of {@value #REVIEWS}: {@code security}, {@code standards}. */
	public static String reviewBranch(ReviewKind kind) {
		return kind.name().toLowerCase(Locale.ROOT);
	}

	/** Room for dozens of rounds of changes; a run that needs more has a problem. */
	static final int MAX_NODE_EXECUTIONS = 500;

	private static final Log logger = LogFactory.getLog(PipelineGraph.class);

	private static final ParameterizedTypeReference<ApprovalDecision> DECISION = ParameterizedTypeReference
		.forType(ApprovalDecision.class);

	private final Triage triage;

	private final PullRequests pullRequests;

	private final Branches branches;

	private final CheckpointStore checkpoints;

	private final PipelineProperties properties;

	public PipelineGraph(Triage triage, PullRequests pullRequests, Branches branches, CheckpointStore checkpoints,
			PipelineProperties properties) {
		this.triage = triage;
		this.pullRequests = pullRequests;
		this.branches = branches;
		this.checkpoints = checkpoints;
		this.properties = properties;
	}

	/**
	 * The pipeline of one run, which checkpoints after every node.
	 * @param runId the run
	 * @param ownerId who started it: the pull request is theirs
	 * @param agents the run's agents, acting as its owner
	 */
	public GraphAgent<Ticket, PipelineOutcome> agent(String runId, String ownerId, RunAgents agents) {
		return GraphAgent.builder(graph(new Steps(runId, ownerId, agents)))
			.name("sdlc-pipeline")
			.description("Ticket in, reviewed and approved pull request out")
			// The budget counts every node of the run, across resumes: each round of changes
			// takes 6, and each review round 5
			.attribute(GraphWalker.MAX_ITERATIONS, context -> MAX_NODE_EXECUTIONS)
			.enable(new CheckpointFeature(this.checkpoints))
			.build();
	}

	Graph<Ticket, PipelineOutcome> graph(Steps steps) {
		Node<Ticket, Plan> triage = AgentNodes.builder(TRIAGE)
			.inputType(Ticket.class)
			.outputType(Plan.class)
			.action(steps::triage)
			.build();
		Node<Round, Change> implement = AgentNodes.builder(IMPLEMENT)
			.inputType(Round.class)
			.outputType(Change.class)
			.action(steps::implement)
			.build();
		List<Node<Change, Review>> branches = List.of(steps.review(ReviewKind.SECURITY),
				steps.review(ReviewKind.STANDARDS));
		Node<Change, Reviewed> reviews = AgentNodes.parallel(REVIEWS, branches, SelectionPolicy.<Review>all(),
				Steps::merge, Reviewed.class);
		Node<Reviewed, Candidate> deploy = AgentNodes.builder(DEPLOY)
			.inputType(Reviewed.class)
			.outputType(Candidate.class)
			.action(steps::deploy)
			.build();
		Node<Candidate, Decided> approve = AgentNodes.builder(APPROVE)
			.inputType(Candidate.class)
			.outputType(Decided.class)
			.action(Steps::approve)
			.build();
		Node<Decided, PipelineOutcome> openPullRequest = AgentNodes.builder(OPEN_PULL_REQUEST)
			.inputType(Decided.class)
			.outputType(PipelineOutcome.class)
			.action(steps::openPullRequest)
			.build();
		Node<PipelineOutcome, PipelineOutcome> cleanup = AgentNodes.builder(CLEANUP)
			.inputType(PipelineOutcome.class)
			.outputType(PipelineOutcome.class)
			.action(steps::cleanup)
			.build();

		int maxReviewRounds = this.properties.maxReviewRounds();
		return Graph.builder()
			.inputType(Ticket.class)
			.outputType(PipelineOutcome.class)
			.build(graph -> graph.edge(graph.start, triage)
				.transformingEdge(triage, implement, Round::first)
				.edge(implement, reviews)
				// The outgoing edges of a node are tried in order
				.edge(reviews, implement,
						reviewed -> reviewed.verdict().blocking()
								&& reviewed.change().round().reviewRounds() < maxReviewRounds,
						Reviewed::sendBack)
				.edge(reviews, deploy)
				.edge(deploy, approve)
				.conditionalEdge(approve, openPullRequest, decided -> decided.is(Kind.APPROVED))
				.edge(approve, implement, decided -> decided.is(Kind.CHANGES_REQUESTED), Decided::changesRequested)
				.transformingEdge(approve, cleanup, Decided::rejected)
				.edge(openPullRequest, cleanup)
				.edge(cleanup, graph.end));
	}

	/**
	 * What the nodes do, for one run.
	 */
	final class Steps {

		private final String runId;

		private final String ownerId;

		private final RunAgents agents;

		Steps(String runId, String ownerId, RunAgents agents) {
			this.runId = runId;
			this.ownerId = ownerId;
			this.agents = agents;
		}

		Plan triage(Ticket ticket, ExecutionContext context) {
			Triage triage = PipelineGraph.this.triage;
			announce(context, TRIAGE, triage.profile());
			return triage.plan(ticket, context);
		}

		Change implement(Round round, ExecutionContext context) {
			ChangeSummary summary = call(Role.CODER, this.agents.coder(), round.request(), context, CODER);
			return new Change(round, summary);
		}

		Node<Change, Review> review(ReviewKind kind) {
			return AgentNodes.builder(reviewBranch(kind))
				.inputType(Change.class)
				.outputType(Review.class)
				.action((Change change, ExecutionContext context) -> new Review(change,
						call(Role.REVIEWER, this.agents.reviewer(), change.reviewRequest(kind), context, REVIEWER)))
				.build();
		}

		static Reviewed merge(List<@Nullable Review> reviews) {
			List<Review> done = reviews.stream().filter(Objects::nonNull).toList();
			if (done.isEmpty()) {
				throw new IllegalStateException("No review completed");
			}
			Change change = done.get(0).change();
			List<ReviewReport> reports = done.stream().map(Review::report).toList();
			return new Reviewed(change, new ReviewVerdict(change.summary().headSha(), reports));
		}

		/**
		 * The dev deployment. A deployer that fails doesn't fail the run: the approver
		 * can still read the change, and is told why there is nothing to try.
		 */
		Candidate deploy(Reviewed reviewed, ExecutionContext context) {
			Change change = reviewed.change();
			DeployRequest request = new DeployRequest(change.plan().repo(), change.summary().headSha());
			try {
				DeployResult result = call(Role.DEPLOYER, this.agents.deployer(), request, context, DEPLOYER);
				return new Candidate(reviewed, result, null);
			}
			catch (RuntimeException ex) {
				if (Failures.stopsTheRun(ex)) {
					throw ex;
				}
				FailureReason reason = Failures.reason(ex);
				logger.warn("The dev deployment of run " + this.runId + " failed (" + reason.text()
						+ "); the run goes on to approval", ex);
				return new Candidate(reviewed, null, reason);
			}
		}

		/**
		 * Stops the run for the approver, then, once resumed, hands on their decision.
		 * Like {@code AgentNodes.interrupt}, but the decision travels with the candidate,
		 * which the nodes after it need.
		 */
		static Decided approve(Candidate candidate, ExecutionContext context) {
			ApprovalDecision decision = context.consumeResumeValue(DECISION);
			if (decision != null) {
				return new Decided(candidate, decision);
			}
			throw new InteractionRequiredException(candidate.packet(), context.getRunId(), context.getPath() + APPROVE);
		}

		PipelineOutcome openPullRequest(Decided decided, ExecutionContext context) {
			Change change = decided.change();
			Plan plan = change.plan();
			PullRequestDraft draft = new PullRequestDraft(plan.repo().fullName(), change.summary().branch(),
					plan.repo().baseBranch(), plan.title(), PullRequestBody.render(this.runId, decided),
					PipelineGraph.this.properties.draftPullRequests());
			PullRequest pullRequest = PipelineGraph.this.pullRequests.open(this.ownerId, draft);
			return new PipelineOutcome(PipelineOutcome.Result.PULL_REQUEST_OPENED, plan.repo(),
					change.summary().branch(), change.summary().headSha(), change.round().iteration(),
					pullRequest, decided.decision().comment());
		}

		/**
		 * Every host releases the run, and a rejected run's branch is deleted. Never fails
		 * the run: a host that can't be reached releases it once it has been idle long
		 * enough.
		 */
		PipelineOutcome cleanup(PipelineOutcome outcome, ExecutionContext context) {
			try {
				this.agents.release(outcome.repo().name());
			}
			catch (RuntimeException ex) {
				if (Failures.stopsTheRun(ex)) {
					throw ex;
				}
				logger.warn("Could not release run " + this.runId + " on the hosts", ex);
			}
			if (outcome.result() == PipelineOutcome.Result.REJECTED && isRunBranch(outcome)) {
				try {
					PipelineGraph.this.branches.delete(this.ownerId, outcome.repo().fullName(), outcome.branch());
				}
				catch (RuntimeException ex) {
					logger.warn("Could not delete the branch " + outcome.branch() + " of rejected run " + this.runId,
							ex);
				}
			}
			return outcome;
		}

		/** A branch the run made: never the base branch, nor one without the runs' prefix. */
		private static boolean isRunBranch(PipelineOutcome outcome) {
			String branch = outcome.branch();
			return RunBranch.isOne(branch) && !branch.equals(outcome.repo().baseBranch());
		}

		/**
		 * Runs a host's agent as a subagent of the node, keeping its conversation to
		 * itself, once the run has heard what its host says it runs with.
		 */
		private <I, O> O call(Role role, Agent<I, O> agent, I input, ExecutionContext context, String name) {
			announce(context, name, this.agents.profile(role));
			return agent.nestedResult(input, context, name, ExecutionContextPropagation.ISOLATED).output();
		}

		/**
		 * Publishes what the node's agent of the given name runs with, if that is known.
		 */
		private static void announce(ExecutionContext context, String name, @Nullable AgentProfile profile) {
			if (profile != null) {
				context.getPipeline().publish(new AgentProfiled(context.getPath() + name + "/", profile));
			}
		}

	}

}
