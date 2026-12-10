-- DigiBank V5: Automated Three-Tier Ledger Reconciliation Snapshots

CREATE TABLE reconciliation_runs (
    id                         UUID PRIMARY KEY,
    triggered_by               VARCHAR(32) NOT NULL CHECK (triggered_by IN ('SCHEDULED', 'MANUAL')),
    triggered_by_user_id       UUID        NULL REFERENCES users (id) ON DELETE SET NULL,
    status                     VARCHAR(24) NOT NULL CHECK (status IN ('HEALTHY', 'DISCREPANCY_DETECTED')),
    journal_entries_checked    BIGINT      NOT NULL,
    unbalanced_journals_count  BIGINT      NOT NULL,
    currency_imbalance_count   BIGINT      NOT NULL,
    account_balance_mismatches BIGINT      NOT NULL,
    details                    JSONB       NOT NULL,
    executed_at                TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_reconciliation_runs_time ON reconciliation_runs (executed_at DESC);
