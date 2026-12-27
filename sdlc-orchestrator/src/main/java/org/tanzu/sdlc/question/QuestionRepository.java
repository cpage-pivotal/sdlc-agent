package org.tanzu.sdlc.question;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import org.tanzu.sdlc.question.Question.Status;
import org.tanzu.sdlc.run.Actor;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The runs' chats ({@code questions}).
 */
public class QuestionRepository {

	private static final String COLUMNS = "id, run_id, seq, agent, question, status, answer, asked_at, answered_at";

	private final JdbcClient jdbc;

	private final Clock clock;

	public QuestionRepository(JdbcClient jdbc, Clock clock) {
		this.jdbc = jdbc;
		this.clock = clock;
	}

	/**
	 * Adds a question to the end of its run's chat.
	 */
	public Question insert(String id, String runId, Actor agent, String question) {
		this.jdbc.sql("INSERT INTO questions (id, run_id, seq, agent, question, status, asked_at) SELECT :id, :run, "
				+ "COALESCE(MAX(seq), 0) + 1, :agent, :question, :status, :now FROM questions WHERE run_id = :run")
			.param("id", id)
			.param("run", runId)
			.param("agent", agent.name())
			.param("question", question)
			.param("status", Status.ANSWERING.name())
			.param("now", now())
			.update();
		return find(id).orElseThrow();
	}

	/**
	 * A question ended.
	 */
	public Question ended(String id, Status status, String answer) {
		this.jdbc.sql("UPDATE questions SET status = :status, answer = :answer, answered_at = :now WHERE id = :id")
			.param("status", status.name())
			.param("answer", answer)
			.param("now", now())
			.param("id", id)
			.update();
		return find(id).orElseThrow();
	}

	public Optional<Question> find(String id) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM questions WHERE id = :id")
			.param("id", id)
			.query(QuestionRepository::question)
			.optional();
	}

	/**
	 * A run's chat, oldest first.
	 */
	public List<Question> findByRun(String runId) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM questions WHERE run_id = :run ORDER BY seq")
			.param("run", runId)
			.query(QuestionRepository::question)
			.list();
	}

	/**
	 * Fails the questions recorded as being answered.
	 * @return how many were
	 */
	public int failOpen(String reason) {
		return this.jdbc
			.sql("UPDATE questions SET status = :failed, answer = :answer, answered_at = :now WHERE status = :open")
			.param("failed", Status.FAILED.name())
			.param("answer", reason)
			.param("now", now())
			.param("open", Status.ANSWERING.name())
			.update();
	}

	private static Question question(ResultSet rs, int row) throws SQLException {
		Timestamp answered = rs.getTimestamp("answered_at");
		return new Question(rs.getString("id"), rs.getString("run_id"), rs.getLong("seq"),
				Actor.valueOf(rs.getString("agent")), rs.getString("question"), Status.valueOf(rs.getString("status")),
				rs.getString("answer"), rs.getTimestamp("asked_at").toInstant(),
				(answered != null) ? answered.toInstant() : null);
	}

	private Timestamp now() {
		return Timestamp.from(Instant.now(this.clock));
	}

}
