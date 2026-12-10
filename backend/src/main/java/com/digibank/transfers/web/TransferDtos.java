package com.digibank.transfers.web;

import com.digibank.risk.domain.InferenceEngineType;
import com.digibank.risk.domain.RiskBand;
import com.digibank.risk.service.RiskScoringService.ReasonContribution;
import com.digibank.transfers.domain.ScheduledTransferStatus;
import com.digibank.transfers.domain.TransferStatus;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * DTOs for real-time transfers, step-up MFA challenges, and recurring schedules.
 */
public final class TransferDtos {

    private TransferDtos() {
    }

    public record CreateTransferRequest(
            @NotNull(message = "Source account ID is required")
            UUID sourceAccountId,

            UUID recipientAccountId,

            @Size(max = 32)
            String recipientAccountNumber,

            @Positive(message = "Amount must be strictly positive")
            @Max(value = 1_000_000_000L, message = "Single transfer exceeds maximum")
            long amountMinor,

            @NotBlank(message = "Currency is required")
            @Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be a 3-letter ISO-4217 code")
            String currency,

            @Size(max = 32)
            String category,

            @Size(max = 255)
            String description,

            Boolean deviceIpMismatch,
            Boolean cardChannel,
            Boolean onlineChannel,
            Boolean internationalChannel
    ) {
        public boolean isDeviceIpMismatch() {
            return Boolean.TRUE.equals(deviceIpMismatch);
        }

        public boolean isCardChannel() {
            return Boolean.TRUE.equals(cardChannel);
        }

        public boolean isOnlineChannel() {
            return Boolean.TRUE.equals(onlineChannel);
        }

        public boolean isInternationalChannel() {
            return Boolean.TRUE.equals(internationalChannel);
        }
    }

    public record VerifyMfaRequest(
            @NotBlank(message = "OTP code is required")
            @Pattern(regexp = "^\\d{6}$", message = "OTP code must be 6 digits")
            String otpCode
    ) {
    }

    public record TransferResponse(
            UUID id,
            UUID sourceAccountId,
            UUID recipientAccountId,
            String recipientAccountNumber,
            long amountMinor,
            String currency,
            String category,
            String description,
            TransferStatus status,
            RiskBand riskBand,
            double riskScore,
            InferenceEngineType inferenceEngine,
            long inferenceLatencyMicros,
            List<ReasonContribution> reasonCodes,
            UUID journalEntryId,
            UUID holdId,
            UUID mfaChallengeId,
            Instant mfaExpiresAt,
            String demoOtpCode,
            Instant createdAt,
            Instant updatedAt
    ) {
    }

    public record CreateScheduledTransferRequest(
            @NotNull UUID sourceAccountId,
            UUID recipientAccountId,
            @Size(max = 32) String recipientAccountNumber,
            @Positive @Max(1_000_000_000L) long amountMinor,
            @NotBlank @Pattern(regexp = "^[A-Z]{3}$") String currency,
            @Size(max = 32) String category,
            @Size(max = 255) String description,
            @Min(1) @Max(365) int recurrenceDays,
            Instant firstRunAt
    ) {
    }

    public record UpdateScheduleStatusRequest(
            @NotNull Long version,
            @NotNull ScheduledTransferStatus status
    ) {
    }

    public record ScheduledTransferResponse(
            UUID id,
            UUID sourceAccountId,
            UUID recipientAccountId,
            long amountMinor,
            String currency,
            String category,
            String description,
            int recurrenceDays,
            Instant nextRunAt,
            ScheduledTransferStatus status,
            int failureCount,
            String lastError,
            long version
    ) {
    }
}
