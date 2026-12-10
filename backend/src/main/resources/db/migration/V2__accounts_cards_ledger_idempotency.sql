-- DigiBank V2: Accounts, Virtual Debit Cards, Double-Entry Immutable Ledger, Holds, and Idempotency

CREATE TABLE accounts (
    id                      UUID PRIMARY KEY,
    owner_user_id           UUID        NULL REFERENCES users (id) ON DELETE RESTRICT,
    account_number          VARCHAR(32) NOT NULL UNIQUE,
    account_category        VARCHAR(16) NOT NULL CHECK (account_category IN ('CUSTOMER', 'INTERNAL')),
    account_type            VARCHAR(32) NOT NULL CHECK (
        account_type IN (
            'CHECKING',
            'SAVINGS',
            'EXTERNAL_CLEARING_ASSET',
            'FEE_REVENUE_INCOME',
            'SETTLEMENT_SUSPENSE'
        )
    ),
    currency                VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    status                  VARCHAR(24) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FROZEN', 'CLOSED')),
    posted_balance_minor    BIGINT      NOT NULL DEFAULT 0,
    pending_holds_minor     BIGINT      NOT NULL DEFAULT 0 CHECK (pending_holds_minor >= 0),
    available_balance_minor BIGINT      NOT NULL DEFAULT 0,
    created_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at              TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    CONSTRAINT chk_available_balance_equation CHECK (
        available_balance_minor = posted_balance_minor - pending_holds_minor
    ),
    CONSTRAINT chk_customer_non_negative_available CHECK (
        account_category = 'INTERNAL' OR available_balance_minor >= 0
    ),
    CONSTRAINT chk_customer_owner_required CHECK (
        (account_category = 'CUSTOMER' AND owner_user_id IS NOT NULL)
        OR (account_category = 'INTERNAL' AND owner_user_id IS NULL)
    )
);

CREATE INDEX idx_accounts_owner ON accounts (owner_user_id, created_at DESC);
CREATE UNIQUE INDEX idx_accounts_internal_type_currency
    ON accounts (account_type, currency)
    WHERE account_category = 'INTERNAL';

CREATE TABLE virtual_cards (
    id                    UUID PRIMARY KEY,
    account_id            UUID        NOT NULL REFERENCES accounts (id) ON DELETE RESTRICT,
    owner_user_id         UUID        NOT NULL REFERENCES users (id) ON DELETE RESTRICT,
    masked_pan            VARCHAR(19) NOT NULL,
    expiry_month          SMALLINT    NOT NULL CHECK (expiry_month BETWEEN 1 AND 12),
    expiry_year           SMALLINT    NOT NULL CHECK (expiry_year >= 2026),
    status                VARCHAR(24) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'FROZEN', 'CANCELLED')),
    daily_limit_minor     BIGINT      NOT NULL CHECK (daily_limit_minor > 0),
    online_enabled        BOOLEAN     NOT NULL DEFAULT TRUE,
    international_enabled BOOLEAN     NOT NULL DEFAULT FALSE,
    version               BIGINT      NOT NULL DEFAULT 0,
    created_at            TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at            TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_virtual_cards_owner ON virtual_cards (owner_user_id, created_at DESC);
CREATE INDEX idx_virtual_cards_account ON virtual_cards (account_id);

CREATE TABLE journal_entries (
    id                UUID PRIMARY KEY,
    reference_type    VARCHAR(32)  NOT NULL,
    reference_id      UUID         NULL,
    description       VARCHAR(255) NOT NULL,
    reverses_entry_id UUID         NULL REFERENCES journal_entries (id) ON DELETE RESTRICT,
    created_at        TIMESTAMPTZ  NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_journal_entries_ref ON journal_entries (reference_type, reference_id);

CREATE TRIGGER trg_journal_entries_immutable
    BEFORE UPDATE OR DELETE ON journal_entries
    FOR EACH ROW
    EXECUTE FUNCTION prevent_immutable_mutation();

-- Monthly range-partitioned immutable double-entry ledger lines
CREATE TABLE ledger_lines (
    id                  UUID        NOT NULL,
    journal_entry_id    UUID        NOT NULL REFERENCES journal_entries (id) ON DELETE RESTRICT,
    account_id          UUID        NOT NULL REFERENCES accounts (id) ON DELETE RESTRICT,
    direction           VARCHAR(8)  NOT NULL CHECK (direction IN ('DEBIT', 'CREDIT')),
    amount_minor        BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency            VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    balance_after_minor BIGINT      NOT NULL,
    created_at          TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE TABLE ledger_lines_2026_12 PARTITION OF ledger_lines
    FOR VALUES FROM ('2026-12-01 00:00:00+00') TO ('2027-01-01 00:00:00+00');

CREATE TABLE ledger_lines_2027_01 PARTITION OF ledger_lines
    FOR VALUES FROM ('2027-01-01 00:00:00+00') TO ('2027-02-01 00:00:00+00');

CREATE TABLE ledger_lines_default PARTITION OF ledger_lines DEFAULT;

CREATE INDEX idx_ledger_lines_account_cursor ON ledger_lines (account_id, created_at DESC, id DESC);
CREATE INDEX idx_ledger_lines_journal ON ledger_lines (journal_entry_id);

CREATE TRIGGER trg_ledger_lines_immutable
    BEFORE UPDATE OR DELETE ON ledger_lines
    FOR EACH ROW
    EXECUTE FUNCTION prevent_immutable_mutation();

CREATE TABLE account_holds (
    id           UUID PRIMARY KEY,
    account_id   UUID        NOT NULL REFERENCES accounts (id) ON DELETE RESTRICT,
    transfer_id  UUID        NULL,
    amount_minor BIGINT      NOT NULL CHECK (amount_minor > 0),
    currency     VARCHAR(3)  NOT NULL CHECK (char_length(currency) = 3),
    status       VARCHAR(24) NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'CAPTURED', 'RELEASED')),
    reason       VARCHAR(64) NOT NULL,
    expires_at   TIMESTAMPTZ NULL,
    created_at   TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at   TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_account_holds_account_status ON account_holds (account_id, status);
CREATE INDEX idx_account_holds_expiry ON account_holds (expires_at) WHERE status = 'ACTIVE';

CREATE TABLE idempotency_keys (
    id              UUID PRIMARY KEY,
    user_id         UUID         NOT NULL REFERENCES users (id) ON DELETE CASCADE,
    endpoint        VARCHAR(128) NOT NULL,
    idempotency_key VARCHAR(128) NOT NULL,
    request_hash    VARCHAR(64)  NOT NULL,
    status          VARCHAR(24)  NOT NULL CHECK (status IN ('IN_PROGRESS', 'COMPLETED', 'FAILED')),
    http_status     INT          NULL,
    response_body   TEXT         NULL,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT NOW(),
    CONSTRAINT uq_idempotency_scope UNIQUE (user_id, endpoint, idempotency_key)
);

-- Seed system-level internal accounts for USD so deposits/withdrawals/fees obey strict zero-sum conservation
INSERT INTO accounts (
    id, owner_user_id, account_number, account_category, account_type, currency, status,
    posted_balance_minor, pending_holds_minor, available_balance_minor
) VALUES
    ('00000000-0000-0000-0000-000000000001', NULL, 'SYS-EXT-CLR-USD', 'INTERNAL', 'EXTERNAL_CLEARING_ASSET', 'USD', 'ACTIVE', 0, 0, 0),
    ('00000000-0000-0000-0000-000000000002', NULL, 'SYS-FEE-REV-USD', 'INTERNAL', 'FEE_REVENUE_INCOME', 'USD', 'ACTIVE', 0, 0, 0),
    ('00000000-0000-0000-0000-000000000003', NULL, 'SYS-STL-SUS-USD', 'INTERNAL', 'SETTLEMENT_SUSPENSE', 'USD', 'ACTIVE', 0, 0, 0);
