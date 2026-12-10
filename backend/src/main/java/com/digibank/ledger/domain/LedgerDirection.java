package com.digibank.ledger.domain;

/**
 * Double-entry posting direction where CREDIT increases and DEBIT decreases signed balances.
 */
public enum LedgerDirection {
    DEBIT(-1L),
    CREDIT(1L);

    private final long sign;

    LedgerDirection(long sign) {
        this.sign = sign;
    }

    public long signedAmount(long positiveAmountMinor) {
        return Math.multiplyExact(sign, positiveAmountMinor);
    }

    public LedgerDirection opposite() {
        return this == DEBIT ? CREDIT : DEBIT;
    }
}
