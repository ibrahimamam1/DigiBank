package com.digibank.transfers.domain;

/**
 * State machine lifecycle of a money transfer.
 */
public enum TransferStatus {
    POSTED,
    AWAITING_MFA,
    HELD_FOR_REVIEW,
    REJECTED,
    EXPIRED,
    REVERSED
}
