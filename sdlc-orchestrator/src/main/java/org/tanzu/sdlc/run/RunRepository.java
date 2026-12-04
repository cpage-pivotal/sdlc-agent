package org.tanzu.sdlc.run;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import org.jspecify.annotations.Nullable;
import org.tanzu.agent.a2a.failure.FailureReason;
import org.tanzu.sdlc.contract.DeployResult;
import org.tanzu.sdlc.pipeline.ApprovalDecision;
import org.tanzu.sdlc.pipeline.ApprovalPacket;
import org.tanzu.sdlc.ticket.Ticket;
import tools.jackson.databind.json.JsonMapper;

import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * The runs' records ({@code runs}) and their event logs ({@code run_events}), which the
 * UI replays when it joins a run late or reconnects.
 *
 * <p>
 * Each update touches only its own columns: a run's own thread records its stages while
 * the API records what its owner does, though never at the same time for one run.
 */
public class RunRepository {

	private static final String COLUMNS = "id, owner, repository, branch, ticket, status, stage, iteration, decision, "
			+ "pull_request, deploy_url, failure, created_at, updated_at";

	private final JdbcClient jdbc;

	private final JsonMapper json;

	private final Clock clock;

	public RunRepository(JdbcClient jdbc, JsonMapper json, Clock clock) {
		this.jdbc = jdbc;
		this.json = json;
		this.clock = clock;
	}

	public void insert(Run run) {
		this.jdbc.sql("INSERT INTO runs (" + COLUMNS + ") VALUES (:id, :owner, :repository, :branch, :ticket, :status, "
				+ ":stage, :iteration, :decision, :pullRequest, :deployUrl, :failure, :createdAt, :updatedAt)")
			.param("id", run.id())
			.param("owner", run.owner())
			.param("repository", run.repository())
			.param("branch", run.branch())
			.param("ticket", write(run.ticket()))
			.param("status", run.status().name())
			.param("stage", run.stage())
			.param("iteration", run.iteration())
			.param("decision", write(run.decision()))
			.param("pullRequest", run.pullRequest())
			.param("deployUrl", run.deployUrl())
			.param("failure", write(run.failure()))
			.param("createdAt", Timestamp.from(run.createdAt()))
			.param("updatedAt", Timestamp.from(run.updatedAt()))
			.update();
	}

	public Optional<Run> find(String id) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM runs WHERE id = :id")
			.param("id", id)
			.query(this::run)
			.optional();
	}

	/**
	 * A user's runs, the most recent first.
	 */
	public List<Run> findByOwner(String owner, int limit) {
		return this.jdbc.sql("SELECT " + COLUMNS + " FROM runs WHERE owner = :owner ORDER BY created_at DESC LIMIT :limit")
			.param("owner", owner)
			.param("limit", limit)
			.query(this::run)
			.list();
	}

	/**
	 * The ids of the runs recorded as executing.
	 */
	public List<String> findRunning() {
		return this.jdbc.sql("SELECT id FROM runs WHERE status = :status")
			.param("status", RunStatus.RUNNING.name())
			.query(String.class)
			.list();
	}

	/**
	 * The run is at a stage of the pipeline.
	 */
	public void stage(String id, String stage, int iteration) {
		this.jdbc.sql("UPDATE runs SET stage = :stage, iteration = :iteration, updated_at = :now WHERE id = :id")
			.param("stage", stage)
			.param("iteration", iteration)
			.param("now", now())
			.param("id", id)
			.update();
	}

	/**
	 * The run's dev deployment changed: deployed, or gone (absent).
	 */
	public void deployUrl(String id, @Nullable String url) {
		this.jdbc.sql("UPDATE runs SET deploy_url = :url, updated_at = :now WHERE id = :id")
			.param("url", url)
			.param("now", now())
			.param("id", id)
			.update();
	}

	/**
	 * The run's status changed.
	 * @param failure why it failed, recorded as given (cleared when absent)
	 */
	public void status(String id, RunStatus status, @Nullable FailureReason failure) {
		this.jdbc.sql("UPDATE runs SET status = :status, failure = :failure, updated_at = :now WHERE id = :id")
			.param("status", status.name())
			.param("failure", write(failure))
			.param("now", now())
			.param("id", id)
			.update();
	}

	/**
	 * The run stopped for its owner's decision on the given change.
	 */
	public void awaitingApproval(String id, ApprovalPacket packet) {
		DeployResult deploy = packet.deploy();
		this.jdbc.sql("UPDATE runs SET status = :status, approval = :approval, deploy_url = :url, failure = NULL, "
				+ "updated_at = :now WHERE id = :id")
			.param("status", RunStatus.AWAITING_APPROVAL.name())
			.param("approval", write(packet))
			.param("url", (deploy != null && deploy.deployed()) ? deploy.url() : null)
			.param("now", now())
			.param("id", id)
			.update();
	}

	/**
	 * The run's owner decided, and the run goes on.
	 */
	public void decided(String id, ApprovalDecision decision) {
		this.jdbc.sql("UPDATE runs SET status = :status, decision = :decision, failure = NULL, updated_at = :now "
				+ "WHERE id = :id")
			.param("status", RunStatus.RUNNING.name())
			.param("decision", write(decision))
			.param("now", now())
			.param("id", id)
			.update();
	}

	/**
	 * The pipeline ran to its end: the pull request, or the rejection.
	 */
	public void completed(String id, RunStatus status, @Nullable String pullRequest) {
		this.jdbc.sql("UPDATE runs SET status = :status, pull_request = :pullRequest, deploy_url = NULL, "
				+ "failure = NULL, updated_at = :now WHERE id = :id")
			.param("status", status.name())
			.param("pullRequest", pullRequest)
			.param("now", now())
			.param("id", id)
			.update();
	}

	/**
	 * Puts back the status, failure and decision of a run as recorded before: what an
	 * action that could not start the run undoes.
	 */
	public void restore(Run run) {
		this.jdbc.sql("UPDATE runs SET status = :status, failure = :failure, decision = :decision, updated_at = :now "
				+ "WHERE id = :id")
			.param("status", run.status().name())
			.param("failure", write(run.failure()))
			.param("decision", write(run.decision()))
			.param("now", now())
			.param("id", run.id())
			.update();
	}

	/**
	 * What the approver was last shown.
	 */
	public Optional<ApprovalPacket> approval(String id) {
		return this.jdbc.sql("SELECT approval FROM runs WHERE id = :id AND approval IS NOT NULL")
			.param("id", id)
			.query(String.class)
			.optional()
			.map(approval -> this.json.readValue(approval, ApprovalPacket.class));
	}

	/**
	 * Adds an event to the run's log.
	 * @param seq its place in the log, one after the last
	 */
	public StoredEvent append(String runId, long seq, String type, String payload) {
		Instant at = Instant.now(this.clock);
		this.jdbc.sql("INSERT INTO run_events (run_id, seq, type, payload, created_at) VALUES (:run, :seq, :type, "
				+ ":payload, :at)")
			.param("run", runId)
			.param("seq", seq)
			.param("type", type)
			.param("payload", payload)
			.param("at", Timestamp.from(at))
			.update();
		return new StoredEvent(seq, type, payload, at);
	}

	/**
	 * The run's events after the given one, in order.
	 */
	public List<StoredEvent> events(String runId, long afterSeq) {
		return this.jdbc.sql("SELECT seq, type, payload, created_at FROM run_events WHERE run_id = :run AND seq > :after "
				+ "ORDER BY seq")
			.param("run", runId)
			.param("after", afterSeq)
			.query((rs, row) -> new StoredEvent(rs.getLong("seq"), rs.getString("type"), rs.getString("payload"),
					rs.getTimestamp("created_at").toInstant()))
			.list();
	}

	/**
	 * The place of the run's last event, 0 if it has none.
	 */
	public long lastSeq(String runId) {
		return this.jdbc.sql("SELECT COALESCE(MAX(seq), 0) FROM run_events WHERE run_id = :run")
			.param("run", runId)
			.query(Long.class)
			.single();
	}

	private Run run(ResultSet rs, int row) throws SQLException {
		return new Run(rs.getString("id"), rs.getString("owner"), rs.getString("repository"), rs.getString("branch"),
				Objects.requireNonNull(read(rs.getString("ticket"), Ticket.class)), RunStatus.valueOf(rs.getString("status")),
				rs.getString("stage"), rs.getInt("iteration"), read(rs.getString("decision"), ApprovalDecision.class),
				rs.getString("pull_request"), rs.getString("deploy_url"),
				read(rs.getString("failure"), FailureReason.class), rs.getTimestamp("created_at").toInstant(),
				rs.getTimestamp("updated_at").toInstant());
	}

	private @Nullable String write(@Nullable Object value) {
		return (value != null) ? this.json.writeValueAsString(value) : null;
	}

	private <T> @Nullable T read(@Nullable String value, Class<T> type) {
		return (value != null) ? this.json.readValue(value, type) : null;
	}

	private Timestamp now() {
		return Timestamp.from(Instant.now(this.clock));
	}

}
