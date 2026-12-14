CREATE TABLE tickets (
    id                  BIGSERIAL PRIMARY KEY,
    external_ticket_id  VARCHAR(128) NOT NULL UNIQUE,
    customer_email      VARCHAR(255) NOT NULL,
    subject             VARCHAR(255) NOT NULL,
    body                TEXT NOT NULL,
    vulnerable_customer BOOLEAN NOT NULL DEFAULT FALSE,
    category            VARCHAR(32) NOT NULL,
    priority            VARCHAR(8) NOT NULL,
    sentiment           VARCHAR(32) NOT NULL,
    team_queue          VARCHAR(32) NOT NULL,
    status              VARCHAR(32) NOT NULL,
    confidence          DOUBLE PRECISION NOT NULL,
    reasoning           TEXT NOT NULL,
    draft_reply         TEXT NOT NULL,
    fallback_used       BOOLEAN NOT NULL DEFAULT FALSE,
    reviewed_by         VARCHAR(128),
    review_notes        TEXT,
    reviewed_at         TIMESTAMPTZ,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_tickets_queue_filter
    ON tickets (status, team_queue, priority, created_at DESC);

CREATE TABLE triage_audit_log (
    id                 BIGSERIAL PRIMARY KEY,
    external_ticket_id VARCHAR(128) NOT NULL,
    attempt_number     INTEGER NOT NULL,
    actor              VARCHAR(128) NOT NULL,
    prompt_version     VARCHAR(64) NOT NULL,
    outcome            VARCHAR(32) NOT NULL,
    fallback_used      BOOLEAN NOT NULL DEFAULT FALSE,
    latency_ms         BIGINT NOT NULL DEFAULT 0,
    prompt_tokens      INTEGER NOT NULL DEFAULT 0,
    completion_tokens  INTEGER NOT NULL DEFAULT 0,
    cost_usd           NUMERIC(12, 6) NOT NULL DEFAULT 0,
    detail             TEXT,
    created_at         TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_triage_audit_ticket
    ON triage_audit_log (external_ticket_id, created_at ASC);
