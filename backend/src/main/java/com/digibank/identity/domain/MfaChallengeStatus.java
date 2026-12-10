package com.digibank.identity.domain;

/**
 * Verification lifecycle state of a step-up OTP challenge.
 */
public enum MfaChallengeStatus {
    PENDING,
    VERIFIED,
    LOCKED,
    EXPIRED
}
