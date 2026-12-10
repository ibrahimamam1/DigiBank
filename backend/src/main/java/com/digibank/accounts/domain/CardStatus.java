package com.digibank.accounts.domain;

/**
 * Operational state of a virtual debit card.
 */
public enum CardStatus {
    ACTIVE,
    FROZEN,
    CANCELLED
}
