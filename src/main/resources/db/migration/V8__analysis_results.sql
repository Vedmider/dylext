-- Immutable analysis envelopes + self-contained evidence, kept under TTL/ring retention so the
-- gateway stays stateless across get_evidence drill-down (§13). Evidence persists resolved text
-- spans (AF-11/ST-03): drill-down never needs the originating snapshot to still exist.
CREATE TABLE analysis_results (
    analysis_id   TEXT PRIMARY KEY,
    seq           BIGSERIAL,
    repo_id       TEXT        NOT NULL,
    repo_revision TEXT        NOT NULL,
    workflow      TEXT        NOT NULL,
    token_budget  INT         NOT NULL,
    tokens_used   INT         NOT NULL,
    omitted       JSONB       NOT NULL DEFAULT '[]',
    limitations   JSONB       NOT NULL DEFAULT '[]',
    created_at    TIMESTAMPTZ NOT NULL DEFAULT now(),
    expires_at    TIMESTAMPTZ NOT NULL
);
CREATE INDEX analysis_results_expires_idx ON analysis_results (expires_at);
CREATE INDEX analysis_results_seq_idx     ON analysis_results (seq);

CREATE TABLE evidence_items (
    analysis_id      TEXT    NOT NULL REFERENCES analysis_results (analysis_id) ON DELETE CASCADE,
    evidence_id      TEXT    NOT NULL,
    seq              INT     NOT NULL,
    category         TEXT    NOT NULL,
    subject_uri      TEXT    NOT NULL,
    repo_path        TEXT    NOT NULL,
    start_line       INT     NOT NULL,
    end_line         INT     NOT NULL,
    revision         TEXT    NOT NULL,
    source_provider  TEXT    NOT NULL,
    freshness        TEXT    NOT NULL,
    content          TEXT    NOT NULL,
    token_cost       INT     NOT NULL,
    included_initial BOOLEAN NOT NULL,
    PRIMARY KEY (analysis_id, evidence_id)
);
CREATE INDEX evidence_items_analysis_idx ON evidence_items (analysis_id);
