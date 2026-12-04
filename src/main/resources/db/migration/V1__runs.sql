-- Kept to types and syntax that PostgreSQL and H2 (PostgreSQL mode, used by the tests) share:
-- JSON payloads are TEXT, not JSONB.

-- One pipeline run: who started it, against what, and where it is now.
CREATE TABLE runs (
    id            VARCHAR(64)  PRIMARY KEY,
    owner         VARCHAR(255) NOT NULL,          -- the user's principal name; every external action runs as them
    repository    VARCHAR(512) NOT NULL,          -- owner/name on GitHub
    branch        VARCHAR(255) NOT NULL,          -- sdlc/<runId>
    ticket        TEXT         NOT NULL,          -- JSON: the Ticket (issue reference or free text)
    status        VARCHAR(32)  NOT NULL,          -- QUEUED, RUNNING, AWAITING_APPROVAL, SUCCEEDED, REJECTED, FAILED, CANCELLED
    stage         VARCHAR(64),                    -- current graph node, null before the first
    iteration     INTEGER      NOT NULL DEFAULT 0,-- implement/review cycles so far (max 3)
    decision      TEXT,                           -- JSON: the ApprovalDecision, once there is one
    pull_request  VARCHAR(512),                   -- URL, once opened
    deploy_url    VARCHAR(512),                   -- the dev app's URL, if deployed
    created_at    TIMESTAMP WITH TIME ZONE NOT NULL,
    updated_at    TIMESTAMP WITH TIME ZONE NOT NULL
);

CREATE INDEX runs_owner_created ON runs (owner, created_at DESC);

-- The UI's event log, in order, for replay and late join of a run's stream.
CREATE TABLE run_events (
    run_id      VARCHAR(64) NOT NULL REFERENCES runs (id) ON DELETE CASCADE,
    seq         BIGINT      NOT NULL,
    type        VARCHAR(64) NOT NULL,
    payload     TEXT        NOT NULL,             -- JSON
    created_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (run_id, seq)
);

-- Spring AI Agent checkpoints (CheckpointStore), keyed by RunIdentification(runId, sessionId).
-- The latest snapshot only: save() replaces it.
CREATE TABLE checkpoints (
    run_id      VARCHAR(64)  NOT NULL,
    session_id  VARCHAR(255) NOT NULL,
    state       TEXT         NOT NULL,            -- JSON: the serialized ResumeState tree
    updated_at  TIMESTAMP WITH TIME ZONE NOT NULL,
    PRIMARY KEY (run_id, session_id)
);
