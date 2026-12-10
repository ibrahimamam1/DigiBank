-- DigiBank V4: Transfers State Machine, Scheduled Transfers, Transactional Outbox, and Compliance Queue

CREATE TABLE transfers (
    id                   UUID PRIMARY KEY,
    initiator_user_id    UUID             NOT NULL REFERENCES users (id) ON DELETE RESTRICT,
    source_account_id    UUID             NOT NULL REFERENCES accounts (id) ON DELETE RESTRICT,
    recipient_account_id UUID             NOT NULL REFERENCES accounts (id) ON DELETE RESTRICT,
    amount_minor         BIGINT           NOT NULL CHECK (amount_minor > 0),
    currency             VARCHAR(3)       NOT NULL CHECK (char_length(currency) = 3),
    category             VARCHAR(32)      NOT NULL DEFAULT 'TRANSFER',
    description          VARCHAR(255)     NOT NULL,
    status               VARCHAR(32)      NOT NULL CHECK (
        status IN ('POSTED', 'AWAITING_MFA', 'HELD_FOR_REVIEW', 'REJECTED', 'EXPIRED', 'REVERSED')
    ),
    risk_band            VARCHAR(16)      NOT NULL CHECK (risk_band IN ('LOW', 'MEDIUM', 'HIGH')),
    risk_score           DOUBLE PRECISION NOT NULL CHECK (risk_score >= 0.0 AND risk_score <= 1.0),
    journal_entry_id     UUID             NULL REFERENCES journal_entries (id) ON DELETE RESTRICT,
    hold_id              UUID             NULL REFERENCES account_holds (id) ON DELETE RESTRICT,
    mfa_challenge_id     UUID             NULL REFERENCES mfa_challenges (id) ON DELETE RESTRICT,
    correlation_id       VARCHAR(64)      NOT NULL,
    created_at           TIMESTAMPTZ      NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ      NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_transfer_distinct_accounts CHECK (source_account_id <> recipient_account_id)
);

CREATE INDEX idx_transfers_source_cursor ON transfers (source_account_id, created_at DESC);
CREATE INDEX idx_transfers_recipient_cursor ON transfers (recipient_account_id, created_at DESC);
CREATE INDEX idx_transfers_initiator ON transfers (initiator_user_id, created_at DESC);

CREATE TABLE scheduled_transfers (
    id                   UUID PRIMARY KEY,
    user_id              UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    source_account_id    UUID         NOT NULL REFERENCES accounts (id) ON DELETE RESTRICT,
    recipient_account_id UUID         NOT NULL REFERENCES accounts (id) ON DELETE RESTRICT,
    amount_minor         BIGINT       NOT NULL CHECK (amount_minor > 0),
    currency             VARCHAR(3)   NOT NULL CHECK (char_length(currency) = 3),
    category             VARCHAR(32)  NOT NULL DEFAULT 'BILL_PAY',
    description          VARCHAR(255) NOT NULL,
    recurrence_days      INT          NOT NULL CHECK (recurrence_days >= 1 AND recurrence_days <= 365),
    next_run_at          TIMESTAMPTZ  NOT NULL,
    status               VARCHAR(24)  NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'PAUSED', 'COMPLETED')),
    failure_count        INT          NOT NULL DEFAULT 0,
    last_error           VARCHAR(255) NULL,
    version              BIGINT       NOT NULL DEFAULT 0,
    created_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at           TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_scheduled_transfers_due ON scheduled_transfers (next_run_at) WHERE status = 'ACTIVE';
CREATE INDEX idx_scheduled_transfers_user ON scheduled_transfers (user_id, created_at DESC);

CREATE TABLE outbox_events (
    id             UUID PRIMARY KEY,
    aggregate_type VARCHAR(48) NOT NULL,
    aggregate_id   UUID        NOT NULL,
    event_type     VARCHAR(64) NOT NULL,
    payload        JSONB       NOT NULL,
    correlation_id VARCHAR(64) NOT NULL,
    published_at   TIMESTAMPTZ NULL,
    retry_count    INT         NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_outbox_unpublished ON outbox_events (created_at) WHERE published_at IS NULL;

CREATE TABLE compliance_cases (
    id                  UUID PRIMARY KEY,
    transfer_id         UUID        NOT NULL UNIQUE REFERENCES transfers (id) ON DELETE RESTRICT,
    risk_assessment_id  UUID        NOT NULL REFERENCES risk_assessments (id) ON DELETE RESTRICT,
    status              VARCHAR(24) NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'APPROVED', 'REJECTED')),
    assigned_officer_id UUID        NULL REFERENCES users (id) ON DELETE SET NULL,
    verdict_rationale   TEXT        NULL,
    resolved_at         TIMESTAMPTZ NULL,
    version             BIGINT      NOT NULL DEFAULT 0,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at          TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_compliance_cases_status ON compliance_cases (status, created_at DESC);
