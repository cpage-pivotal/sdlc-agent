-- What a run's owner asked its agents beside the pipeline, and what they answered: the run's chat.
-- Apart from run_events, which is the pipeline's log alone.
CREATE TABLE questions (
    id           VARCHAR(64) PRIMARY KEY,
    run_id       VARCHAR(64) NOT NULL REFERENCES runs (id) ON DELETE CASCADE,
    seq          BIGINT      NOT NULL,            -- its place in the run's chat, from 1
    agent        VARCHAR(32) NOT NULL,            -- the Actor asked
    question     TEXT        NOT NULL,
    status       VARCHAR(32) NOT NULL,            -- ANSWERING, ANSWERED, STOPPED, FAILED
    answer       TEXT,                            -- Markdown, or why there is none
    asked_at     TIMESTAMP WITH TIME ZONE NOT NULL,
    answered_at  TIMESTAMP WITH TIME ZONE,
    UNIQUE (run_id, seq)
);
