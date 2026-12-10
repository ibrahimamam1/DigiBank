-- DigiBank V3: Hybrid Risk Rules and Real-Time ONNX Risk Assessments

CREATE TABLE risk_rules (
    id                         UUID PRIMARY KEY,
    rule_version               INT              NOT NULL UNIQUE,
    model_version              VARCHAR(64)      NOT NULL,
    medium_threshold           DOUBLE PRECISION NOT NULL CHECK (medium_threshold > 0.0 AND medium_threshold < 1.0),
    high_threshold             DOUBLE PRECISION NOT NULL CHECK (high_threshold > medium_threshold AND high_threshold <= 1.0),
    fallback_mfa_amount_minor  BIGINT           NOT NULL CHECK (fallback_mfa_amount_minor > 0),
    fallback_hold_amount_minor BIGINT           NOT NULL CHECK (fallback_hold_amount_minor > fallback_mfa_amount_minor),
    active                     BOOLEAN          NOT NULL DEFAULT TRUE,
    updated_by_user_id         UUID             NULL,
    created_at                 TIMESTAMPTZ      NOT NULL DEFAULT NOW()
);

CREATE UNIQUE INDEX idx_risk_rules_single_active ON risk_rules (active) WHERE active = TRUE;

INSERT INTO risk_rules (
    id, rule_version, model_version, medium_threshold, high_threshold,
    fallback_mfa_amount_minor, fallback_hold_amount_minor, active
) VALUES (
    '00000000-0000-0000-0000-000000000101',
    1,
    'fraud-lgbm-v1',
    0.35,
    0.75,
    100000,
    500000,
    TRUE
);

CREATE TABLE risk_assessments (
    id                       UUID PRIMARY KEY,
    transfer_id              UUID             NOT NULL,
    source_account_id        UUID             NOT NULL REFERENCES accounts (id) ON DELETE RESTRICT,
    model_version            VARCHAR(64)      NOT NULL,
    rule_version             INT              NOT NULL,
    risk_score               DOUBLE PRECISION NOT NULL CHECK (risk_score >= 0.0 AND risk_score <= 1.0),
    decision_band            VARCHAR(16)      NOT NULL CHECK (decision_band IN ('LOW', 'MEDIUM', 'HIGH')),
    inference_engine         VARCHAR(32)      NOT NULL CHECK (inference_engine IN ('ONNX_RUNTIME', 'RULE_FALLBACK', 'HARD_RULE')),
    inference_latency_micros BIGINT           NOT NULL CHECK (inference_latency_micros >= 0),
    feature_snapshot         JSONB            NOT NULL,
    reason_codes             JSONB            NOT NULL,
    created_at               TIMESTAMPTZ      NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_risk_assessments_transfer ON risk_assessments (transfer_id);
CREATE INDEX idx_risk_assessments_band_time ON risk_assessments (decision_band, created_at DESC);
CREATE INDEX idx_risk_assessments_source_time ON risk_assessments (source_account_id, created_at DESC);
