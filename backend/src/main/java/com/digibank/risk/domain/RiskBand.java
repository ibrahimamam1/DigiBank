package com.digibank.risk.domain;

/**
 * Tiered fraud risk action band determined from calibrated probability and policy thresholds.
 */
public enum RiskBand {
    LOW,
    MEDIUM,
    HIGH
}
