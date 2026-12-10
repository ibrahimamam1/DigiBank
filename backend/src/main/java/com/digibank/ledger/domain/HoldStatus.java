package com.digibank.ledger.domain;

/**
 * Reservation lifecycle state of an {@link AccountHold}.
 */
public enum HoldStatus {
    ACTIVE,
    CAPTURED,
    RELEASED
}
