package com.digibank.transfers.service;

import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.repository.AccountRepository.AccountMeta;
import com.digibank.ledger.service.InsufficientFundsException;
import com.digibank.transfers.domain.ScheduledTransfer;
import com.digibank.transfers.repository.ScheduledTransferRepository;
import com.digibank.transfers.web.TransferDtos.CreateScheduledTransferRequest;
import com.digibank.transfers.web.TransferDtos.CreateTransferRequest;
import com.digibank.transfers.web.TransferDtos.ScheduledTransferResponse;
import com.digibank.transfers.web.TransferDtos.UpdateScheduleStatusRequest;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Manages recurring scheduled transfers and executes due schedules via {@code SKIP LOCKED}.
 */
@Service
public class ScheduledTransferService {

    private final ScheduledTransferRepository repository;
    private final AccountRepository accountRepository;
    private final TransferService transferService;

    public ScheduledTransferService(
            ScheduledTransferRepository repository,
            AccountRepository accountRepository,
            TransferService transferService
    ) {
        this.repository = repository;
        this.accountRepository = accountRepository;
        this.transferService = transferService;
    }

    @Transactional
    public ScheduledTransferResponse create(UUID userId, CreateScheduledTransferRequest req) {
        AccountMeta source = accountRepository.findMetaById(req.sourceAccountId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source account not found"));
        if (source.getAccountCategory() != AccountCategory.CUSTOMER || !userId.equals(source.getOwnerUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to source account");
        }
        UUID recipientId = resolveRecipientId(req);
        if (source.getId().equals(recipientId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Source and recipient accounts must differ");
        }

        String category = req.category() != null && !req.category().isBlank()
                ? req.category().trim().toUpperCase()
                : "BILL_PAY";
        String description = req.description() != null && !req.description().isBlank()
                ? req.description().trim()
                : "Recurring scheduled transfer";
        Instant nextRun = req.firstRunAt() != null ? req.firstRunAt() : Instant.now();

        ScheduledTransfer created = repository.save(new ScheduledTransfer(
                UUID.randomUUID(),
                userId,
                source.getId(),
                recipientId,
                req.amountMinor(),
                req.currency().toUpperCase(),
                category,
                description,
                req.recurrenceDays(),
                nextRun
        ));
        return toResponse(created);
    }

    @Transactional(readOnly = true)
    public List<ScheduledTransferResponse> list(UUID userId) {
        return repository.findByUserIdOrderByCreatedAtDesc(userId).stream()
                .map(ScheduledTransferService::toResponse)
                .toList();
    }

    @Transactional
    public ScheduledTransferResponse updateStatus(UUID userId, UUID scheduleId, UpdateScheduleStatusRequest req) {
        ScheduledTransfer schedule = repository.findByIdAndUserId(scheduleId, userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Schedule not found"));
        if (schedule.getVersion() != req.version()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Schedule modified concurrently");
        }
        schedule.setStatus(req.status());
        return toResponse(repository.saveAndFlush(schedule));
    }

    @Scheduled(fixedDelay = 30_000)
    @Transactional
    public int executeDueSchedules() {
        Instant now = Instant.now();
        List<ScheduledTransfer> dueBatch = repository.claimDueBatch(now, 20);
        int executed = 0;
        for (ScheduledTransfer schedule : dueBatch) {
            String idemKey = "sched:" + schedule.getId() + ":" + LocalDate.now(ZoneOffset.UTC);
            try {
                transferService.initiateTransfer(
                        schedule.getUserId(),
                        "CUSTOMER",
                        "POST:/api/v1/transfers",
                        idemKey,
                        new CreateTransferRequest(
                                schedule.getSourceAccountId(),
                                schedule.getRecipientAccountId(),
                                null,
                                schedule.getAmountMinor(),
                                schedule.getCurrency(),
                                schedule.getCategory(),
                                schedule.getDescription(),
                                false,
                                false,
                                false,
                                false
                        ),
                        "127.0.0.1"
                );
                schedule.markExecuted(now);
                executed++;
            } catch (InsufficientFundsException ex) {
                schedule.recordInsufficientFunds("Paused: insufficient funds");
            } catch (RuntimeException ex) {
                schedule.recordTransientFailure(
                        ex.getMessage() != null ? ex.getMessage().substring(0, Math.min(240, ex.getMessage().length())) : "Transient error",
                        now
                );
            }
            repository.save(schedule);
        }
        return executed;
    }

    private UUID resolveRecipientId(CreateScheduledTransferRequest req) {
        if (req.recipientAccountId() != null) {
            return accountRepository.findMetaById(req.recipientAccountId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipient account not found"))
                    .getId();
        }
        if (req.recipientAccountNumber() != null && !req.recipientAccountNumber().isBlank()) {
            Account acct = accountRepository.findByAccountNumber(req.recipientAccountNumber().trim())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Recipient account number not found"
                    ));
            return acct.getId();
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Recipient account is required");
    }

    private static ScheduledTransferResponse toResponse(ScheduledTransfer s) {
        return new ScheduledTransferResponse(
                s.getId(),
                s.getSourceAccountId(),
                s.getRecipientAccountId(),
                s.getAmountMinor(),
                s.getCurrency(),
                s.getCategory(),
                s.getDescription(),
                s.getRecurrenceDays(),
                s.getNextRunAt(),
                s.getStatus(),
                s.getFailureCount(),
                s.getLastError(),
                s.getVersion()
        );
    }
}
