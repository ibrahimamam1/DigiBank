package com.digibank.accounts.service;

import com.digibank.accounts.domain.CardStatus;
import com.digibank.accounts.domain.VirtualCard;
import com.digibank.accounts.repository.VirtualCardRepository;
import com.digibank.accounts.web.AccountDtos.AccountSummaryResponse;
import com.digibank.accounts.web.AccountDtos.CashMovementRequest;
import com.digibank.accounts.web.AccountDtos.CashMovementResponse;
import com.digibank.accounts.web.AccountDtos.LedgerLineItem;
import com.digibank.accounts.web.AccountDtos.LedgerPageResponse;
import com.digibank.accounts.web.AccountDtos.OpenAccountRequest;
import com.digibank.audit.service.AuditService;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.domain.AccountStatus;
import com.digibank.ledger.domain.AccountType;
import com.digibank.ledger.domain.JournalEntry;
import com.digibank.ledger.domain.LedgerDirection;
import com.digibank.ledger.domain.LedgerLine;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.repository.AccountRepository.AccountMeta;
import com.digibank.ledger.repository.JournalEntryRepository;
import com.digibank.ledger.repository.LedgerLineRepository;
import com.digibank.ledger.service.LedgerPostingService;
import com.digibank.ledger.service.LedgerPostingService.PostingLeg;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Manages customer Checking/Savings accounts, external clearing deposits/withdrawals, and ledger queries.
 */
@Service
public class AccountService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final AccountRepository accountRepository;
    private final VirtualCardRepository virtualCardRepository;
    private final LedgerLineRepository ledgerLineRepository;
    private final JournalEntryRepository journalEntryRepository;
    private final LedgerPostingService ledgerPostingService;
    private final AuditService auditService;

    public AccountService(
            AccountRepository accountRepository,
            VirtualCardRepository virtualCardRepository,
            LedgerLineRepository ledgerLineRepository,
            JournalEntryRepository journalEntryRepository,
            LedgerPostingService ledgerPostingService,
            AuditService auditService
    ) {
        this.accountRepository = accountRepository;
        this.virtualCardRepository = virtualCardRepository;
        this.ledgerLineRepository = ledgerLineRepository;
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerPostingService = ledgerPostingService;
        this.auditService = auditService;
    }

    @Transactional(readOnly = true)
    public List<AccountSummaryResponse> listCustomerAccounts(UUID userId) {
        return accountRepository.findByOwnerUserIdAndStatusNotOrderByCreatedAtAsc(userId, AccountStatus.CLOSED).stream()
                .map(AccountService::toSummary)
                .toList();
    }

    @Transactional
    public AccountSummaryResponse openCustomerAccount(UUID userId, OpenAccountRequest request, String ipAddress) {
        if (request.accountType() != AccountType.CHECKING && request.accountType() != AccountType.SAVINGS) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Customers may only open CHECKING or SAVINGS accounts"
            );
        }
        String currency = request.currency().toUpperCase();
        ensureExternalClearingExists(currency);

        String prefix = request.accountType() == AccountType.CHECKING ? "CHK" : "SAV";
        String accountNumber = generateUniqueAccountNumber(prefix);

        Account account = new Account(
                UUID.randomUUID(),
                userId,
                accountNumber,
                AccountCategory.CUSTOMER,
                request.accountType(),
                currency
        );
        accountRepository.save(account);

        auditService.record(
                userId,
                "CUSTOMER",
                ipAddress,
                "ACCOUNT_OPENED",
                "Account",
                account.getId().toString(),
                null,
                Map.of(
                        "accountNumber", account.getAccountNumber(),
                        "accountType", account.getAccountType().name(),
                        "currency", account.getCurrency()
                )
        );
        return toSummary(account);
    }

    @Transactional
    public void closeCustomerAccount(UUID userId, String role, UUID accountId, String ipAddress) {
        requireOwnedCustomerAccountMeta(userId, accountId);

        Account account = accountRepository.findAllByIdInOrderByIdAscForUpdate(List.of(accountId)).stream()
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));

        if (account.getAccountType() != AccountType.CHECKING && account.getAccountType() != AccountType.SAVINGS) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Only CHECKING or SAVINGS accounts can be closed"
            );
        }
        if (account.getStatus() == AccountStatus.CLOSED) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found");
        }
        if (account.getPendingHoldsMinor() > 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot delete an account with pending holds. Wait for holds to settle or be released."
            );
        }
        if (account.getPostedBalanceMinor() != 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Cannot delete an account with a non-zero balance. Transfer or withdraw remaining funds first."
            );
        }

        List<VirtualCard> linkedCards = virtualCardRepository.findByAccountId(accountId);
        int cancelledCards = 0;
        for (VirtualCard card : linkedCards) {
            if (card.getStatus() != CardStatus.CANCELLED) {
                card.updateControls(CardStatus.CANCELLED, card.getDailyLimitMinor(), false, false);
                cancelledCards++;
            }
        }
        if (cancelledCards > 0) {
            virtualCardRepository.saveAll(linkedCards);
        }

        account.setStatus(AccountStatus.CLOSED);
        accountRepository.save(account);

        auditService.record(
                userId,
                role,
                ipAddress,
                "ACCOUNT_CLOSED",
                "Account",
                account.getId().toString(),
                Map.of("status", "ACTIVE"),
                Map.of(
                        "status", "CLOSED",
                        "accountNumber", account.getAccountNumber(),
                        "accountType", account.getAccountType().name(),
                        "currency", account.getCurrency(),
                        "cancelledCards", cancelledCards
                )
        );
    }

    @Transactional
    public CashMovementResponse deposit(
            UUID userId,
            String role,
            CashMovementRequest request,
            String ipAddress
    ) {
        AccountMeta target = requireOwnedCustomerAccountMeta(userId, request.accountId());
        String currency = request.currency().toUpperCase();
        UUID clearingId = ensureExternalClearingId(currency);

        String description = request.description() != null && !request.description().isBlank()
                ? request.description().trim()
                : "External ACH deposit to " + target.getAccountNumber();

        JournalEntry entry = ledgerPostingService.postBalancedEntry(
                "DEPOSIT",
                target.getId(),
                description,
                null,
                List.of(
                        new PostingLeg(clearingId, LedgerDirection.DEBIT, request.amountMinor(), currency),
                        new PostingLeg(target.getId(), LedgerDirection.CREDIT, request.amountMinor(), currency)
                )
        );

        Account refreshed = accountRepository.findById(target.getId()).orElseThrow();
        auditService.record(
                userId,
                role,
                ipAddress,
                "DEPOSIT_POSTED",
                "Account",
                target.getId().toString(),
                null,
                Map.of(
                        "journalEntryId", entry.getId().toString(),
                        "amountMinor", request.amountMinor(),
                        "currency", currency
                )
        );
        return new CashMovementResponse(
                entry.getId(),
                refreshed.getId(),
                "DEPOSIT",
                request.amountMinor(),
                currency,
                refreshed.getPostedBalanceMinor(),
                refreshed.getPendingHoldsMinor(),
                refreshed.getAvailableBalanceMinor(),
                entry.getCreatedAt()
        );
    }

    @Transactional
    public CashMovementResponse withdraw(
            UUID userId,
            String role,
            CashMovementRequest request,
            String ipAddress
    ) {
        AccountMeta source = requireOwnedCustomerAccountMeta(userId, request.accountId());
        String currency = request.currency().toUpperCase();
        UUID clearingId = ensureExternalClearingId(currency);

        String description = request.description() != null && !request.description().isBlank()
                ? request.description().trim()
                : "External ACH withdrawal from " + source.getAccountNumber();

        JournalEntry entry = ledgerPostingService.postBalancedEntry(
                "WITHDRAWAL",
                source.getId(),
                description,
                null,
                List.of(
                        new PostingLeg(source.getId(), LedgerDirection.DEBIT, request.amountMinor(), currency),
                        new PostingLeg(clearingId, LedgerDirection.CREDIT, request.amountMinor(), currency)
                )
        );

        Account refreshed = accountRepository.findById(source.getId()).orElseThrow();
        auditService.record(
                userId,
                role,
                ipAddress,
                "WITHDRAWAL_POSTED",
                "Account",
                source.getId().toString(),
                null,
                Map.of(
                        "journalEntryId", entry.getId().toString(),
                        "amountMinor", request.amountMinor(),
                        "currency", currency
                )
        );
        return new CashMovementResponse(
                entry.getId(),
                refreshed.getId(),
                "WITHDRAWAL",
                request.amountMinor(),
                currency,
                refreshed.getPostedBalanceMinor(),
                refreshed.getPendingHoldsMinor(),
                refreshed.getAvailableBalanceMinor(),
                entry.getCreatedAt()
        );
    }

    @Transactional(readOnly = true)
    public LedgerPageResponse getLedgerPage(UUID userId, UUID accountId, String cursor, int limit) {
        requireOwnedCustomerAccountMeta(userId, accountId);
        int boundedLimit = Math.clamp(limit, 1, 100);
        PageRequest pageRequest = PageRequest.of(0, boundedLimit + 1);

        List<LedgerLine> rows;
        if (cursor == null || cursor.isBlank()) {
            rows = ledgerLineRepository.findFirstPage(accountId, pageRequest);
        } else {
            CursorToken decoded = decodeCursor(cursor);
            rows = ledgerLineRepository.findNextPage(accountId, decoded.createdAt(), decoded.id(), pageRequest);
        }

        boolean hasMore = rows.size() > boundedLimit;
        List<LedgerLine> pageRows = hasMore ? rows.subList(0, boundedLimit) : rows;

        List<UUID> journalIds = pageRows.stream()
                .map(LedgerLine::getJournalEntryId)
                .distinct()
                .toList();
        Map<UUID, JournalEntry> journalById = journalIds.isEmpty()
                ? Map.of()
                : journalEntryRepository.findAllById(journalIds).stream()
                        .collect(Collectors.toMap(JournalEntry::getId, Function.identity()));

        List<LedgerLineItem> items = pageRows.stream()
                .map(line -> {
                    JournalEntry entry = journalById.get(line.getJournalEntryId());
                    return new LedgerLineItem(
                            line.getId(),
                            line.getJournalEntryId(),
                            entry != null ? entry.getReferenceType() : "UNKNOWN",
                            entry != null ? entry.getReferenceId() : null,
                            entry != null ? entry.getDescription() : "",
                            line.getDirection(),
                            line.getAmountMinor(),
                            line.getCurrency(),
                            line.getBalanceAfterMinor(),
                            line.getCreatedAt()
                    );
                })
                .toList();

        String nextCursor = null;
        if (hasMore && !pageRows.isEmpty()) {
            LedgerLine last = pageRows.getLast();
            nextCursor = encodeCursor(last.getCreatedAt(), last.getId());
        }
        return new LedgerPageResponse(items, nextCursor, hasMore);
    }

    private AccountMeta requireOwnedCustomerAccountMeta(UUID userId, UUID accountId) {
        AccountMeta account = accountRepository.findMetaById(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        if (account.getAccountCategory() != AccountCategory.CUSTOMER || !userId.equals(account.getOwnerUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to account");
        }
        return account;
    }

    private UUID ensureExternalClearingId(String currency) {
        return accountRepository.findInternalAccountId(
                        AccountCategory.INTERNAL,
                        AccountType.EXTERNAL_CLEARING_ASSET,
                        currency
                )
                .orElseGet(() -> ensureExternalClearingExists(currency).getId());
    }

    private Account ensureExternalClearingExists(String currency) {
        return accountRepository.findByAccountCategoryAndAccountTypeAndCurrency(
                        AccountCategory.INTERNAL,
                        AccountType.EXTERNAL_CLEARING_ASSET,
                        currency
                )
                .orElseGet(() -> accountRepository.save(new Account(
                        UUID.randomUUID(),
                        null,
                        "SYS-EXT-CLR-" + currency,
                        AccountCategory.INTERNAL,
                        AccountType.EXTERNAL_CLEARING_ASSET,
                        currency
                )));
    }

    private String generateUniqueAccountNumber(String prefix) {
        for (int attempt = 0; attempt < 10; attempt++) {
            int p1 = 1000 + SECURE_RANDOM.nextInt(9000);
            int p2 = 1000 + SECURE_RANDOM.nextInt(9000);
            String candidate = prefix + "-" + p1 + "-" + p2;
            if (accountRepository.findByAccountNumber(candidate).isEmpty()) {
                return candidate;
            }
        }
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();
    }

    private static AccountSummaryResponse toSummary(Account account) {
        return new AccountSummaryResponse(
                account.getId(),
                account.getAccountNumber(),
                account.getAccountCategory(),
                account.getAccountType(),
                account.getCurrency(),
                account.getStatus(),
                account.getPostedBalanceMinor(),
                account.getPendingHoldsMinor(),
                account.getAvailableBalanceMinor(),
                account.getCreatedAt()
        );
    }

    private static String encodeCursor(Instant createdAt, UUID id) {
        String raw = createdAt.toString() + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private static CursorToken decodeCursor(String cursor) {
        try {
            String raw = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
            String[] parts = raw.split("\\|", 2);
            if (parts.length != 2) {
                throw new IllegalArgumentException("Malformed cursor");
            }
            return new CursorToken(Instant.parse(parts[0]), UUID.fromString(parts[1]));
        } catch (IllegalArgumentException | java.time.format.DateTimeParseException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid pagination cursor");
        }
    }

    private record CursorToken(Instant createdAt, UUID id) {
    }
}
