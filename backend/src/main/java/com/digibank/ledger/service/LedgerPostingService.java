package com.digibank.ledger.service;

import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountHold;
import com.digibank.ledger.domain.AccountStatus;
import com.digibank.ledger.domain.HoldStatus;
import com.digibank.ledger.domain.JournalEntry;
import com.digibank.ledger.domain.LedgerDirection;
import com.digibank.ledger.domain.LedgerLine;
import com.digibank.ledger.repository.AccountHoldRepository;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.repository.JournalEntryRepository;
import com.digibank.ledger.repository.LedgerLineRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Single authoritative accounting core enforcing double-entry zero-sum conservation,
 * deterministic sorted-UUID pessimistic locking, and immutable journal/line writes.
 */
@Service
public class LedgerPostingService {

    private final AccountRepository accountRepository;
    private final JournalEntryRepository journalEntryRepository;
    private final LedgerLineRepository ledgerLineRepository;
    private final AccountHoldRepository accountHoldRepository;

    @PersistenceContext
    private EntityManager entityManager;

    public LedgerPostingService(
            AccountRepository accountRepository,
            JournalEntryRepository journalEntryRepository,
            LedgerLineRepository ledgerLineRepository,
            AccountHoldRepository accountHoldRepository
    ) {
        this.accountRepository = accountRepository;
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerLineRepository = ledgerLineRepository;
        this.accountHoldRepository = accountHoldRepository;
    }

    public record PostingLeg(
            UUID accountId,
            LedgerDirection direction,
            long amountMinor,
            String currency
    ) {
    }

    @Transactional
    public JournalEntry postBalancedEntry(
            String referenceType,
            UUID referenceId,
            String description,
            UUID reversesEntryId,
            List<PostingLeg> legs
    ) {
        validateLegs(legs);

        List<UUID> sortedIds = legs.stream()
                .map(PostingLeg::accountId)
                .distinct()
                .sorted(Comparator.comparing(UUID::toString))
                .toList();

        Map<UUID, Account> lockedAccounts = lockAccountsInOrder(sortedIds);
        Instant now = Instant.now();

        JournalEntry entry = new JournalEntry(
                UUID.randomUUID(),
                referenceType,
                referenceId,
                description,
                reversesEntryId,
                now
        );
        journalEntryRepository.save(entry);

        List<LedgerLine> lines = new ArrayList<>(legs.size());
        for (PostingLeg leg : legs) {
            Account account = lockedAccounts.get(leg.accountId());
            if (account == null) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found: " + leg.accountId());
            }
            if (account.getStatus() != AccountStatus.ACTIVE) {
                throw new ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "Account is not active: " + account.getAccountNumber()
                );
            }
            if (!account.getCurrency().equalsIgnoreCase(leg.currency())) {
                throw new ResponseStatusException(
                        HttpStatus.UNPROCESSABLE_CONTENT,
                        "Currency mismatch for account " + account.getAccountNumber()
                );
            }

            long delta = leg.direction().signedAmount(leg.amountMinor());
            account.applyPostedDelta(delta);
            if (account.isCustomerAccount() && account.getAvailableBalanceMinor() < 0) {
                throw new InsufficientFundsException(
                        "Insufficient available funds in account " + account.getAccountNumber()
                );
            }

            lines.add(new LedgerLine(
                    UUID.randomUUID(),
                    entry.getId(),
                    account.getId(),
                    leg.direction(),
                    leg.amountMinor(),
                    account.getCurrency(),
                    account.getPostedBalanceMinor(),
                    now
            ));
        }

        accountRepository.saveAll(lockedAccounts.values());
        ledgerLineRepository.saveAll(lines);
        return entry;
    }

    @Transactional
    public JournalEntry transferBetweenAccounts(
            UUID sourceAccountId,
            UUID targetAccountId,
            long amountMinor,
            String currency,
            UUID referenceId,
            String referenceType,
            String description
    ) {
        if (sourceAccountId.equals(targetAccountId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Source and target accounts must differ");
        }
        return postBalancedEntry(
                referenceType,
                referenceId,
                description,
                null,
                List.of(
                        new PostingLeg(sourceAccountId, LedgerDirection.DEBIT, amountMinor, currency),
                        new PostingLeg(targetAccountId, LedgerDirection.CREDIT, amountMinor, currency)
                )
        );
    }

    @Transactional
    public AccountHold placeHold(
            UUID accountId,
            UUID transferId,
            long amountMinor,
            String currency,
            String reason,
            Instant expiresAt
    ) {
        if (amountMinor <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must be strictly positive");
        }
        Map<UUID, Account> locked = lockAccountsInOrder(List.of(accountId));
        Account account = locked.get(accountId);
        if (account == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found");
        }
        if (account.getStatus() != AccountStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Account is not active");
        }
        if (!account.getCurrency().equalsIgnoreCase(currency)) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Currency mismatch");
        }
        if (account.getAvailableBalanceMinor() < amountMinor) {
            throw new InsufficientFundsException("Insufficient available funds for hold");
        }

        account.placeHold(amountMinor);
        accountRepository.save(account);

        AccountHold hold = new AccountHold(
                UUID.randomUUID(),
                accountId,
                transferId,
                amountMinor,
                account.getCurrency(),
                reason,
                expiresAt
        );
        return accountHoldRepository.save(hold);
    }

    @Transactional
    public JournalEntry captureHoldAndPost(
            UUID holdId,
            UUID recipientAccountId,
            String referenceType,
            UUID referenceId,
            String description
    ) {
        AccountHold hold = accountHoldRepository.findById(holdId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Hold not found"));
        if (hold.getStatus() != HoldStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Hold is no longer active");
        }
        if (hold.getAccountId().equals(recipientAccountId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Source and recipient must differ");
        }

        List<UUID> sortedIds = List.of(hold.getAccountId(), recipientAccountId).stream()
                .sorted(Comparator.comparing(UUID::toString))
                .toList();
        Map<UUID, Account> locked = lockAccountsInOrder(sortedIds);

        Account source = locked.get(hold.getAccountId());
        Account recipient = locked.get(recipientAccountId);
        if (source == null || recipient == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found");
        }
        if (source.getStatus() != AccountStatus.ACTIVE || recipient.getStatus() != AccountStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Both accounts must be active");
        }
        if (!source.getCurrency().equals(recipient.getCurrency())) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Currency mismatch");
        }

        hold.markCaptured();
        source.captureHoldAndDebit(hold.getAmountMinor());
        recipient.applyPostedDelta(hold.getAmountMinor());

        Instant now = Instant.now();
        JournalEntry entry = new JournalEntry(
                UUID.randomUUID(),
                referenceType,
                referenceId,
                description,
                null,
                now
        );
        journalEntryRepository.save(entry);
        ledgerLineRepository.saveAll(List.of(
                new LedgerLine(
                        UUID.randomUUID(),
                        entry.getId(),
                        source.getId(),
                        LedgerDirection.DEBIT,
                        hold.getAmountMinor(),
                        source.getCurrency(),
                        source.getPostedBalanceMinor(),
                        now
                ),
                new LedgerLine(
                        UUID.randomUUID(),
                        entry.getId(),
                        recipient.getId(),
                        LedgerDirection.CREDIT,
                        hold.getAmountMinor(),
                        recipient.getCurrency(),
                        recipient.getPostedBalanceMinor(),
                        now
                )
        ));
        accountHoldRepository.save(hold);
        accountRepository.saveAll(List.of(source, recipient));
        return entry;
    }

    @Transactional
    public AccountHold releaseHold(UUID holdId) {
        AccountHold hold = accountHoldRepository.findById(holdId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Hold not found"));
        if (hold.getStatus() != HoldStatus.ACTIVE) {
            return hold;
        }
        Map<UUID, Account> locked = lockAccountsInOrder(List.of(hold.getAccountId()));
        Account account = locked.get(hold.getAccountId());
        if (account == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found");
        }
        hold.markReleased();
        account.releaseHold(hold.getAmountMinor());
        accountRepository.save(account);
        return accountHoldRepository.save(hold);
    }

    @Transactional
    public JournalEntry reverseJournalEntry(UUID originalJournalEntryId, UUID referenceId, String description) {
        JournalEntry original = journalEntryRepository.findById(originalJournalEntryId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Original journal entry not found"));
        List<LedgerLine> originalLines = ledgerLineRepository.findByJournalEntryIdOrderByCreatedAtAsc(original.getId());
        if (originalLines.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_CONTENT, "Journal entry has no lines");
        }

        List<PostingLeg> compensatingLegs = originalLines.stream()
                .map(line -> new PostingLeg(
                        line.getAccountId(),
                        line.getDirection().opposite(),
                        line.getAmountMinor(),
                        line.getCurrency()
                ))
                .toList();

        return postBalancedEntry(
                "REVERSAL",
                referenceId,
                description,
                original.getId(),
                compensatingLegs
        );
    }

    private Map<UUID, Account> lockAccountsInOrder(List<UUID> sortedIds) {
        List<Account> lockedList = accountRepository.findAllByIdInOrderByIdAscForUpdate(sortedIds);
        for (Account account : lockedList) {
            // Defeat Hibernate L1 cache if an upstream caller loaded an unlocked Account snapshot in this TX
            entityManager.refresh(account);
        }
        return lockedList.stream()
                .collect(Collectors.toMap(
                        Account::getId,
                        a -> a,
                        (a, b) -> a,
                        LinkedHashMap::new
                ));
    }

    private static void validateLegs(List<PostingLeg> legs) {
        if (legs == null || legs.size() < 2) {
            throw new IllegalArgumentException("A balanced journal entry requires at least two legs");
        }
        Map<String, Long> netByCurrency = new LinkedHashMap<>();
        for (PostingLeg leg : legs) {
            if (leg.amountMinor() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Amount must be strictly positive");
            }
            String currency = leg.currency().toUpperCase();
            long signed = leg.direction().signedAmount(leg.amountMinor());
            netByCurrency.merge(currency, signed, Math::addExact);
        }
        for (Map.Entry<String, Long> entry : netByCurrency.entrySet()) {
            if (entry.getValue() != 0L) {
                throw new IllegalStateException(
                        "Unbalanced journal entry for currency " + entry.getKey() + ": net=" + entry.getValue()
                );
            }
        }
    }
}
