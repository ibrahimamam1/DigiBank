package com.digibank.ledger.domain;

/**
 * Supported customer and internal system account types.
 */
public enum AccountType {
    CHECKING,
    SAVINGS,
    EXTERNAL_CLEARING_ASSET,
    FEE_REVENUE_INCOME,
    SETTLEMENT_SUSPENSE
}
