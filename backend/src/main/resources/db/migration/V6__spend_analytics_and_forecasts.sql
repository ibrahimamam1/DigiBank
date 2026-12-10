-- DigiBank V6: Spend Analytics, Recurring Bills, Modified Z-Score Anomalies, and 30-Day Cash-Flow Forecasts

CREATE TABLE cashflow_forecasts (
    id                      UUID PRIMARY KEY,
    account_id              UUID        NOT NULL REFERENCES accounts (id) ON DELETE CASCADE,
    forecast_date           DATE        NOT NULL,
    projected_balance_minor BIGINT      NOT NULL,
    lower_bound_minor       BIGINT      NOT NULL,
    upper_bound_minor       BIGINT      NOT NULL,
    computed_at             TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_cashflow_account_date UNIQUE (account_id, forecast_date)
);

CREATE INDEX idx_cashflow_account_date ON cashflow_forecasts (account_id, forecast_date ASC);

CREATE TABLE recurring_bills (
    id                    UUID PRIMARY KEY,
    account_id            UUID             NOT NULL REFERENCES accounts (id) ON DELETE CASCADE,
    merchant_label        VARCHAR(160)     NOT NULL,
    category              VARCHAR(32)      NOT NULL,
    expected_amount_minor BIGINT           NOT NULL CHECK (expected_amount_minor > 0),
    interval_days         INT              NOT NULL CHECK (interval_days >= 1),
    next_due_date         DATE             NOT NULL,
    confidence            DOUBLE PRECISION NOT NULL CHECK (confidence >= 0.0 AND confidence <= 1.0),
    detected_at           TIMESTAMPTZ      NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_recurring_bills_account ON recurring_bills (account_id, next_due_date ASC);

CREATE TABLE spend_anomalies (
    id                    UUID PRIMARY KEY,
    account_id            UUID             NOT NULL REFERENCES accounts (id) ON DELETE CASCADE,
    ledger_line_id        UUID             NOT NULL,
    category              VARCHAR(32)      NOT NULL,
    amount_minor          BIGINT           NOT NULL CHECK (amount_minor > 0),
    baseline_median_minor BIGINT           NOT NULL,
    modified_z_score      DOUBLE PRECISION NOT NULL,
    severity              VARCHAR(16)      NOT NULL CHECK (severity IN ('MODERATE', 'HIGH')),
    explanation           VARCHAR(255)     NOT NULL,
    occurred_at           TIMESTAMPTZ      NOT NULL,
    detected_at           TIMESTAMPTZ      NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_spend_anomalies_account_time ON spend_anomalies (account_id, occurred_at DESC);
