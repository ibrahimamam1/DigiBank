package com.digibank.compliance.domain;

/**
 * Integrity verdict of a three-tier double-entry ledger reconciliation run.
 */
public enum ReconciliationStatus {
    HEALTHY,
    DISCREPANCY_DETECTED
}
