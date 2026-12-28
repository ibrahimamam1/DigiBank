package com.digibank.accounts.web;

import com.digibank.accounts.domain.CardStatus;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.domain.AccountStatus;
import com.digibank.ledger.domain.AccountType;
import com.digibank.ledger.domain.LedgerDirection;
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
 * Request and response DTOs for accounts, deposits/withdrawals, ledger pages, and virtual cards.
 */
public final class AccountDtos {

    private AccountDtos() {
    }

    public record OpenAccountRequest(
            @NotNull(message = "Account type is required")
            AccountType accountType,

            @NotBlank(message = "Currency is required")
            @Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be a 3-letter ISO-4217 code")
            String currency
    ) {
    }

    public record AccountSummaryResponse(
            UUID id,
            String accountNumber,
            AccountCategory accountCategory,
            AccountType accountType,
            String currency,
            AccountStatus status,
            long postedBalanceMinor,
            long pendingHoldsMinor,
            long availableBalanceMinor,
            Instant createdAt
    ) {
    }

    public record CashMovementRequest(
            @NotNull(message = "Account ID is required")
            UUID accountId,

            @Positive(message = "Amount must be strictly positive")
            @Max(value = 1_000_000_000L, message = "Single cash movement exceeds limit")
            long amountMinor,

            @NotBlank(message = "Currency is required")
            @Pattern(regexp = "^[A-Z]{3}$", message = "Currency must be a 3-letter ISO-4217 code")
            String currency,

            @Size(max = 200, message = "Description must be at most 200 characters")
            String description
    ) {
    }

    public record CashMovementResponse(
            UUID journalEntryId,
            UUID accountId,
            String referenceType,
            long amountMinor,
            String currency,
            long postedBalanceMinor,
            long pendingHoldsMinor,
            long availableBalanceMinor,
            Instant createdAt
    ) {
    }

    public record LedgerLineItem(
            UUID id,
            UUID journalEntryId,
            String referenceType,
            UUID referenceId,
            String description,
            LedgerDirection direction,
            long amountMinor,
            String currency,
            long balanceAfterMinor,
            Instant createdAt
    ) {
    }

    public record LedgerPageResponse(
            List<LedgerLineItem> items,
            String nextCursor,
            boolean hasMore
    ) {
    }

    public record IssueCardRequest(
            @NotNull(message = "Account ID is required")
            UUID accountId,

            @Min(value = 1_000, message = "Daily limit must be at least 1,000 XAF (1000 minor units)")
            @Max(value = 50_000_000, message = "Daily limit exceeds maximum")
            long dailyLimitMinor
    ) {
    }

    public record UpdateCardControlsRequest(
            @NotNull(message = "Version is required for optimistic locking")
            Long version,

            @NotNull(message = "Card status is required")
            CardStatus status,

            @Min(value = 1_000, message = "Daily limit must be at least 1,000 XAF (1000 minor units)")
            @Max(value = 50_000_000, message = "Daily limit exceeds maximum")
            long dailyLimitMinor,

            boolean onlineEnabled,
            boolean internationalEnabled
    ) {
    }

    public record VirtualCardResponse(
            UUID id,
            UUID accountId,
            String maskedPan,
            short expiryMonth,
            short expiryYear,
            CardStatus status,
            long dailyLimitMinor,
            boolean onlineEnabled,
            boolean internationalEnabled,
            long version,
            Instant createdAt,
            Instant updatedAt
    ) {
    }
}
