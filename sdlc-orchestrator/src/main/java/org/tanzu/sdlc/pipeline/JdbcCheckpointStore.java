package org.tanzu.sdlc.pipeline;

import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;

import org.jspecify.annotations.Nullable;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.ai.agent.ResumeState;
import org.springframework.ai.agent.RunIdentification;
import org.springframework.ai.agent.checkpoint.CheckpointStore;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The runs' checkpoints in the database, so that a run stopped for approval, or one that
 * failed, survives a restart of the orchestrator: the latest snapshot of each run, as
 * JSON, in the {@code checkpoints} table.
 *
 * <p>
 * Keyed by the run id, as {@link CheckpointStore} asks; the session id is kept alongside
 * (a pipeline run's session id is its run id). Saves of one run are never concurrent: the
 * graph saves after each node, on the run's own thread, and parallel branches save
 * nothing.
 */
public class JdbcCheckpointStore implements CheckpointStore {

	private final JdbcClient jdbc;

	private final JsonMapper json;

	private final Clock clock;

	public JdbcCheckpointStore(JdbcClient jdbc) {
		this(jdbc, JsonMapper.builder().build(), Clock.systemUTC());
	}

	JdbcCheckpointStore(JdbcClient jdbc, JsonMapper json, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.clock = clock;
	}

	@Override
	public void save(RunIdentification runId, ResumeState snapshot) {
		String state = this.json.writerFor(ResumeState.class).writeValueAsString(snapshot);
		Timestamp now = Timestamp.from(Instant.now(this.clock));
		int updated = this.jdbc
			.sql("UPDATE checkpoints SET session_id = :session, state = :state, updated_at = :now WHERE run_id = :run")
			.param("session", runId.sessionId())
			.param("state", state)
			.param("now", now)
			.param("run", runId.runId())
			.update();
		if (updated == 0) {
			this.jdbc
				.sql("INSERT INTO checkpoints (run_id, session_id, state, updated_at) VALUES (:run, :session, :state, :now)")
				.param("run", runId.runId())
				.param("session", runId.sessionId())
				.param("state", state)
				.param("now", now)
				.update();
		}
	}

	@Override
	public @Nullable ResumeState getLatestSnapshot(RunIdentification runId) {
		return this.jdbc.sql("SELECT state FROM checkpoints WHERE run_id = :run")
			.param("run", runId.runId())
			.query(String.class)
			.optional()
			.map(state -> this.json.readValue(state, ResumeState.class))
			.orElse(null);
	}

	@Override
	public void delete(RunIdentification runId) {
		this.jdbc.sql("DELETE FROM checkpoints WHERE run_id = :run").param("run", runId.runId()).update();
	}

	/**
	 * Whether the run has a checkpoint to go on from.
	 */
	public boolean exists(String runId) {
		return this.jdbc.sql("SELECT COUNT(*) FROM checkpoints WHERE run_id = :run")
			.param("run", runId)
			.query(Integer.class)
			.single() > 0;
	}

}
