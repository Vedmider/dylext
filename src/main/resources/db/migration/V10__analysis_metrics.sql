-- Per-analysis KPI rows (sufficiency + envelope overhead, §10.5/§10.6). No FK to analysis_results:
-- metrics must outlive the analysis TTL. followups counts get_evidence calls against the analysis.
CREATE TABLE analysis_metrics (
    analysis_id     TEXT PRIMARY KEY,
    workflow        TEXT        NOT NULL,
    tokens_used     INT         NOT NULL,
    content_tokens  INT         NOT NULL,
    overhead        DOUBLE PRECISION NOT NULL,
    rows_included   INT         NOT NULL,
    rows_omitted    INT         NOT NULL,
    followups       INT         NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX analysis_metrics_created_idx ON analysis_metrics (created_at);
