package org.tanzu.sdlc.question;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.jspecify.annotations.Nullable;
import org.tanzu.sdlc.agents.RunAgents;
import org.tanzu.sdlc.contract.AgentAnswer;
import org.tanzu.sdlc.contract.AgentNames;
import org.tanzu.sdlc.contract.AgentQuestion;
import org.tanzu.sdlc.contract.AgentQuestion.Exchange;
import org.tanzu.sdlc.contract.ReviewKind;
import org.tanzu.sdlc.contract.Role;
import org.tanzu.sdlc.identity.SignInRequiredException;
import org.tanzu.sdlc.identity.SignedInUser;
import org.tanzu.sdlc.question.Question.Status;
import org.tanzu.sdlc.run.Actor;
import org.tanzu.sdlc.run.Run;
import org.tanzu.sdlc.run.RunEvents;
import org.tanzu.sdlc.run.RunEvents.Announcement;
import org.tanzu.sdlc.run.RunRequestException;
import org.tanzu.sdlc.run.Runs;

import org.springframework.http.HttpStatus;

/**
 * Asks a run's agents its owner's questions, one at a time per agent. A question is
 * answered on a thread of its own, whatever the run is doing meanwhile, and each change
 * to it is announced on the run's stream as {@value #EVENT}.
 */
public class Questions {

	/** The name of the stream's events that carry a {@link Question}. */
	public static final String EVENT = "question";

	static final int MAX_LENGTH = 4000;

	/** How many earlier answers of the agent a question brings along. */
	private static final int EARLIER = 10;

	/** A stop may reach the host before the question does, so it is sent until it works. */
	private static final Duration STOP_EVERY = Duration.ofSeconds(2);

	private static final Log logger = LogFactory.getLog(Questions.class);

	private final Runs runs;

	private final RunAgents.Factory agents;

	private final QuestionRepository repository;

	private final RunEvents events;

	/** The questions being answered, by run and agent. */
	private final Map<Asked, String> open = new ConcurrentHashMap<>();

	public Questions(Runs runs, RunAgents.Factory agents, QuestionRepository repository, RunEvents events) {
		this.runs = runs;
		this.agents = agents;
		this.repository = repository;
		this.events = events;
	}

	/**
	 * A run's chat, oldest first.
	 */
	public List<Question> list(SignedInUser user, String runId) {
		this.runs.get(user, runId);
		return this.repository.findByRun(runId);
	}

	/**
	 * Puts a question to an agent of the run. Returns at once, with the question as it is
	 * being answered.
	 */
	public Question ask(SignedInUser user, String runId, @Nullable Actor agent, @Nullable String text) {
		Run run = this.runs.get(user, runId);
		Recipient recipient = Recipient.of(agent);
		if (text == null || text.isBlank()) {
			throw new IllegalArgumentException("Ask something");
		}
		if (text.length() > MAX_LENGTH) {
			throw new IllegalArgumentException("A question has at most " + MAX_LENGTH + " characters");
		}
		if (run.status().isFinal()) {
			throw RunRequestException.conflict("run_over", "This run is over, and its agents have left");
		}
		String id = UUID.randomUUID().toString();
		Asked asked = new Asked(runId, recipient.actor());
		if (this.open.putIfAbsent(asked, id) != null) {
			throw RunRequestException.conflict("agent_busy", "This agent is still answering your last question");
		}
		try {
			List<Exchange> earlier = earlier(runId, recipient.actor());
			Question question = this.repository.insert(id, runId, recipient.actor(), text.strip());
			announce(question);
			Thread.ofVirtual()
				.name("question-" + id)
				.start(() -> answer(asked, run, question,
						new AgentQuestion(id, recipient.agentName(), question.question(), earlier, run.ticket().repo()),
						recipient.role()));
			return question;
		}
		catch (RuntimeException ex) {
			this.open.remove(asked, id);
			throw ex;
		}
	}

	/**
	 * Stops a question that is being answered. It ends as {@link Status#STOPPED} once the
	 * agent's host has let go of it, which its {@link #EVENT} says.
	 */
	public void stop(SignedInUser user, String runId, String questionId) {
		Run run = this.runs.get(user, runId);
		Question question = this.repository.find(questionId)
			.filter(q -> q.runId().equals(runId))
			.orElseThrow(() -> new RunRequestException(HttpStatus.NOT_FOUND,
					"question_not_found", "No question " + questionId));
		Asked asked = new Asked(runId, question.agent());
		if (!questionId.equals(this.open.get(asked))) {
			return;
		}
		Role role = Recipient.of(question.agent()).role();
		Thread.ofVirtual().name("question-stop-" + questionId).start(() -> {
			try {
				while (questionId.equals(this.open.get(asked))) {
					try {
						this.agents.forRun(runId, run.owner()).stopQuestion(role, questionId);
					}
					catch (RuntimeException ex) {
						logger.info("Could not stop question " + questionId + "; trying again: " + ex.getMessage());
					}
					Thread.sleep(STOP_EVERY);
				}
			}
			catch (InterruptedException ex) {
				Thread.currentThread().interrupt();
			}
		});
	}

	/**
	 * Fails the questions that were being answered when the orchestrator stopped. Their
	 * hosts have deleted the sessions that were answering them, or will.
	 */
	public int failInterrupted() {
		return this.repository.failOpen("The orchestrator restarted before the answer arrived. Ask again.");
	}

	private void answer(Asked asked, Run run, Question question, AgentQuestion request, Role role) {
		Status status;
		String text;
		try {
			AgentAnswer answer = this.agents.forRun(run.id(), run.owner()).ask(role, request);
			status = switch (answer.outcome()) {
				case ANSWERED -> Status.ANSWERED;
				case STOPPED -> Status.STOPPED;
				case UNAVAILABLE, BUSY, FAILED -> Status.FAILED;
			};
			text = answer.text();
		}
		catch (SignInRequiredException ex) {
			status = Status.FAILED;
			text = "Your sign-in has expired. Sign in again, then ask again.";
		}
		catch (RuntimeException ex) {
			logger.warn("Question " + question.id() + " got no answer from " + role.appName(), ex);
			status = Status.FAILED;
			text = "The agent's host did not answer.";
		}
		// Free before it is announced: whoever hears the answer may ask on
		Question ended;
		try {
			ended = this.repository.ended(question.id(), status, text);
		}
		finally {
			this.open.remove(asked, question.id());
		}
		announce(ended);
	}

	private List<Exchange> earlier(String runId, Actor agent) {
		List<Exchange> answered = this.repository.findByRun(runId)
			.stream()
			.filter(q -> q.agent() == agent && q.status() == Status.ANSWERED)
			.map(q -> new Exchange(q.question(), Objects.requireNonNull(q.answer())))
			.toList();
		return answered.subList(Math.max(0, answered.size() - EARLIER), answered.size());
	}

	private void announce(Question question) {
		this.events.announce(question.runId(), new Announcement(EVENT, question));
	}

	private record Asked(String runId, Actor agent) {
	}

	/**
	 * Who a question goes to: the host, and the agent's name there.
	 */
	private record Recipient(Actor actor, Role role, String agentName) {

		static Recipient of(@Nullable Actor actor) {
			return switch (actor) {
				case CODER -> new Recipient(actor, Role.CODER, AgentNames.CODER);
				case SECURITY -> new Recipient(actor, Role.REVIEWER, AgentNames.reviewer(ReviewKind.SECURITY));
				case STANDARDS -> new Recipient(actor, Role.REVIEWER, AgentNames.reviewer(ReviewKind.STANDARDS));
				case DEPLOYER -> new Recipient(actor, Role.DEPLOYER, AgentNames.DEPLOYER);
				case null, default ->
					throw new IllegalArgumentException("Ask the coder, a reviewer or the deployer");
			};
		}

	}

}
