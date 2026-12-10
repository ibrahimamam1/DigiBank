package com.digibank.identity.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Cryptographically bound step-up OTP challenge tied to a medium-risk money transfer.
 */
@Entity
@Table(name = "mfa_challenges")
public class MfaChallenge {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "transfer_id", updatable = false)
    private UUID transferId;

    @Column(name = "binding_hash", nullable = false, length = 64, updatable = false)
    private String bindingHash;

    @Column(name = "otp_hash", nullable = false, length = 255, updatable = false)
    private String otpHash;

    @Column(name = "attempts", nullable = false)
    private int attempts;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private MfaChallengeStatus status;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected MfaChallenge() {
    }

    public MfaChallenge(
            UUID id,
            UUID userId,
            UUID transferId,
            String bindingHash,
            String otpHash,
            Instant expiresAt
    ) {
        this.id = id;
        this.userId = userId;
        this.transferId = transferId;
        this.bindingHash = bindingHash;
        this.otpHash = otpHash;
        this.attempts = 0;
        this.status = MfaChallengeStatus.PENDING;
        this.expiresAt = expiresAt;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getTransferId() {
        return transferId;
    }

    public String getBindingHash() {
        return bindingHash;
    }

    public String getOtpHash() {
        return otpHash;
    }

    public int getAttempts() {
        return attempts;
    }

    public MfaChallengeStatus getStatus() {
        return status;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public boolean isExpired(Instant now) {
        return expiresAt.isBefore(now);
    }

    public int recordFailedAttempt() {
        this.attempts += 1;
        if (this.attempts >= 3) {
            this.status = MfaChallengeStatus.LOCKED;
        }
        return this.attempts;
    }

    public void markVerified() {
        this.status = MfaChallengeStatus.VERIFIED;
    }

    public void markExpired() {
        this.status = MfaChallengeStatus.EXPIRED;
    }
}
