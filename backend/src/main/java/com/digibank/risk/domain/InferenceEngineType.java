package com.digibank.risk.domain;

/**
 * Execution path that produced a risk assessment verdict.
 */
public enum InferenceEngineType {
    ONNX_RUNTIME,
    RULE_FALLBACK,
    HARD_RULE
}
