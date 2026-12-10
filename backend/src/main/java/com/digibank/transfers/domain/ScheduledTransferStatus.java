package com.digibank.transfers.domain;

/**
 * Execution state of a recurring {@link ScheduledTransfer}.
 */
public enum ScheduledTransferStatus {
    ACTIVE,
    PAUSED,
    COMPLETED
}
