package com.digibank.ledger.domain;

/**
 * Processing lifecycle of an idempotent mutating request.
 */
public enum IdempotencyStatus {
    IN_PROGRESS,
    COMPLETED,
    FAILED
}
