package com.digibank.transfers.service;

import com.digibank.events.service.OutboxService;
import com.digibank.identity.domain.MfaChallengeStatus;
import com.digibank.identity.repository.MfaChallengeRepository;
import com.digibank.ledger.domain.AccountHold;
import com.digibank.ledger.domain.HoldStatus;
import com.digibank.ledger.repository.AccountHoldRepository;
import com.digibank.ledger.service.LedgerPostingService;
import com.digibank.transfers.domain.TransferStatus;
import com.digibank.transfers.repository.TransferRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Periodically releases expired {@code AWAITING_MFA} holds and marks their transfers {@code EXPIRED}.
 */
@Service
public class HoldExpirationService {

    private final AccountHoldRepository accountHoldRepository;
    private final TransferRepository transferRepository;
    private final MfaChallengeRepository mfaChallengeRepository;
    private final LedgerPostingService ledgerPostingService;
    private final OutboxService outboxService;

    public HoldExpirationService(
            AccountHoldRepository accountHoldRepository,
            TransferRepository transferRepository,
            MfaChallengeRepository mfaChallengeRepository,
            LedgerPostingService ledgerPostingService,
            OutboxService outboxService
    ) {
        this.accountHoldRepository = accountHoldRepository;
        this.transferRepository = transferRepository;
        this.mfaChallengeRepository = mfaChallengeRepository;
        this.ledgerPostingService = ledgerPostingService;
        this.outboxService = outboxService;
    }

    @Scheduled(fixedDelay = 15_000)
    @Transactional
    public int expireTimedOutMfaHolds() {
        List<AccountHold> expired = accountHoldRepository.findByStatusAndExpiresAtBefore(
                HoldStatus.ACTIVE,
                Instant.now()
        );
        int count = 0;
        for (AccountHold hold : expired) {
            if (!"STEP_UP_MFA".equals(hold.getReason())) {
                continue;
            }
            ledgerPostingService.releaseHold(hold.getId());
            transferRepository.findByHoldId(hold.getId()).ifPresent(transfer -> {
                if (transfer.getStatus() == TransferStatus.AWAITING_MFA) {
                    transfer.markExpired();
                    transferRepository.save(transfer);
                    if (transfer.getMfaChallengeId() != null) {
                        mfaChallengeRepository.findById(transfer.getMfaChallengeId()).ifPresent(challenge -> {
                            if (challenge.getStatus() == MfaChallengeStatus.PENDING) {
                                challenge.markExpired();
                                mfaChallengeRepository.save(challenge);
                            }
                        });
                    }
                    outboxService.enqueue(
                            "Transfer",
                            transfer.getId(),
                            "TransferExpired",
                            Map.of(
                                    "transferId", transfer.getId().toString(),
                                    "initiatorUserId", transfer.getInitiatorUserId().toString(),
                                    "sourceAccountId", transfer.getSourceAccountId().toString(),
                                    "status", TransferStatus.EXPIRED.name()
                            )
                    );
                }
            });
            count++;
        }
        return count;
    }
}
