package com.digibank.ledger.domain;

/**
 * Distinguishes customer-owned accounts from internal system clearing/revenue accounts.
 */
public enum AccountCategory {
    CUSTOMER,
    INTERNAL
}
