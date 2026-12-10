package com.digibank.transfers.service;

import com.digibank.audit.service.AuditService;
import com.digibank.common.metrics.BankingMetrics;
import com.digibank.common.ratelimit.RedisRateLimitService;
import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.compliance.domain.ComplianceCase;
import com.digibank.compliance.repository.ComplianceCaseRepository;
import com.digibank.events.service.OutboxService;
import com.digibank.identity.domain.MfaChallenge;
import com.digibank.identity.domain.MfaChallengeStatus;
import com.digibank.identity.repository.MfaChallengeRepository;
import com.digibank.identity.security.JwtService;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.domain.AccountHold;
import com.digibank.ledger.domain.JournalEntry;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.repository.AccountRepository.AccountMeta;
import com.digibank.ledger.service.IdempotencyService;
import com.digibank.ledger.service.IdempotencyService.IdempotentResult;
import com.digibank.ledger.service.LedgerPostingService;
import com.digibank.risk.domain.RiskBand;
import com.digibank.risk.service.RiskScoringService;
import com.digibank.risk.service.RiskScoringService.PreLockRiskDecision;
import com.digibank.risk.service.RiskScoringService.RiskEvaluationResult;
import com.digibank.risk.service.RiskScoringService.TransferRiskInput;
import com.digibank.transfers.domain.Transfer;
import com.digibank.transfers.domain.TransferStatus;
import com.digibank.transfers.repository.TransferRepository;
import com.digibank.transfers.web.TransferDtos.CreateTransferRequest;
import com.digibank.transfers.web.TransferDtos.TransferResponse;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Orchestrates pre-lock risk scoring, deterministic locking, state-machine branching
 * (POSTED / AWAITING_MFA / HELD_FOR_REVIEW), step-up OTP verification, and outbox emission.
 */
@Service
public class TransferService {

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final long MFA_TTL_SECONDS = 300L;

    private final AccountRepository accountRepository;
    private final TransferRepository transferRepository;
    private final MfaChallengeRepository mfaChallengeRepository;
    private final ComplianceCaseRepository complianceCaseRepository;
    private final RiskScoringService riskScoringService;
    private final LedgerPostingService ledgerPostingService;
    private final IdempotencyService idempotencyService;
    private final OutboxService outboxService;
    private final AuditService auditService;
    private final PasswordEncoder passwordEncoder;
    private final RedisRateLimitService rateLimitService;
    private final BankingMetrics metrics;

    public TransferService(
            AccountRepository accountRepository,
            TransferRepository transferRepository,
            MfaChallengeRepository mfaChallengeRepository,
            ComplianceCaseRepository complianceCaseRepository,
            RiskScoringService riskScoringService,
            LedgerPostingService ledgerPostingService,
            IdempotencyService idempotencyService,
            OutboxService outboxService,
            AuditService auditService,
            PasswordEncoder passwordEncoder,
            RedisRateLimitService rateLimitService,
            BankingMetrics metrics
    ) {
        this.accountRepository = accountRepository;
        this.transferRepository = transferRepository;
        this.mfaChallengeRepository = mfaChallengeRepository;
        this.complianceCaseRepository = complianceCaseRepository;
        this.riskScoringService = riskScoringService;
        this.ledgerPostingService = ledgerPostingService;
        this.idempotencyService = idempotencyService;
        this.outboxService = outboxService;
        this.auditService = auditService;
        this.passwordEncoder = passwordEncoder;
        this.rateLimitService = rateLimitService;
        this.metrics = metrics;
    }

    public record PreparedTransfer(
            UUID transferId,
            AccountMeta source,
            AccountMeta recipient,
            String currency,
            String category,
            String description,
            long amountMinor,
            PreLockRiskDecision riskDecision
    ) {
    }

    public IdempotentResult<TransferResponse> initiateTransfer(
            UUID userId,
            String role,
            String endpoint,
            String idempotencyKey,
            CreateTransferRequest request,
            String ipAddress
    ) {
        return idempotencyService.executeWithPreLock(
                userId,
                endpoint,
                idempotencyKey,
                request,
                HttpStatus.CREATED.value(),
                TransferResponse.class,
                () -> prepareAndScorePreLock(userId, request),
                prepared -> metrics.timeDbSettlement(() -> commitTransferDecision(userId, role, prepared, ipAddress))
        );
    }

    /**
     * Phase 1 (Pre-Lock): Resolves accounts and runs Redis velocity + In-JVM ONNX inference
     * without holding any database lock.
     */
    public PreparedTransfer prepareAndScorePreLock(UUID userId, CreateTransferRequest request) {
        AccountMeta source = accountRepository.findMetaById(request.sourceAccountId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Source account not found"));
        if (source.getAccountCategory() != AccountCategory.CUSTOMER || !userId.equals(source.getOwnerUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to source account");
        }

        AccountMeta recipient = resolveRecipientMeta(request);
        if (source.getId().equals(recipient.getId())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Source and recipient accounts must differ");
        }

        String currency = request.currency().toUpperCase();
        String category = request.category() != null && !request.category().isBlank()
                ? request.category().trim().toUpperCase()
                : "TRANSFER";
        String description = request.description() != null && !request.description().isBlank()
                ? request.description().trim()
                : "Transfer to " + recipient.getAccountNumber();

        UUID transferId = UUID.randomUUID();
        PreLockRiskDecision riskDecision = riskScoringService.evaluatePreLock(new TransferRiskInput(
                transferId,
                source.getId(),
                recipient.getId(),
                request.amountMinor(),
                currency,
                Instant.now(),
                request.isDeviceIpMismatch(),
                request.isCardChannel(),
                request.isOnlineChannel(),
                request.isInternationalChannel()
        ));

        return new PreparedTransfer(
                transferId,
                source,
                recipient,
                currency,
                category,
                description,
                request.amountMinor(),
                riskDecision
        );
    }

    /**
     * Phase 2 (Short ACID Transaction): Acquires deterministic locks, writes ledger/holds,
     * saves transfer + risk assessment + outbox events.
     */
    @Transactional
    public TransferResponse commitTransferDecision(
            UUID userId,
            String role,
            PreparedTransfer prepared,
            String ipAddress
    ) {
        RiskEvaluationResult risk = riskScoringService.persistAssessment(prepared.riskDecision());
        RiskBand band = risk.decisionBand();
        String correlationId = CorrelationIdFilter.currentCorrelationId();

        UUID journalEntryId = null;
        UUID holdId = null;
        UUID mfaChallengeId = null;
        Instant mfaExpiresAt = null;
        String demoOtpCode = null;
        TransferStatus status;

        if (band == RiskBand.LOW) {
            JournalEntry entry = ledgerPostingService.transferBetweenAccounts(
                    prepared.source().getId(),
                    prepared.recipient().getId(),
                    prepared.amountMinor(),
                    prepared.currency(),
                    prepared.transferId(),
                    "TRANSFER",
                    prepared.description()
            );
            journalEntryId = entry.getId();
            status = TransferStatus.POSTED;
        } else if (band == RiskBand.MEDIUM) {
            mfaExpiresAt = Instant.now().plus(MFA_TTL_SECONDS, ChronoUnit.SECONDS);
            AccountHold hold = ledgerPostingService.placeHold(
                    prepared.source().getId(),
                    prepared.transferId(),
                    prepared.amountMinor(),
                    prepared.currency(),
                    "STEP_UP_MFA",
                    mfaExpiresAt
            );
            holdId = hold.getId();

            demoOtpCode = generateSixDigitOtp();
            String bindingHash = computeMfaBindingHash(
                    userId,
                    prepared.transferId(),
                    prepared.amountMinor(),
                    prepared.recipient().getId()
            );
            MfaChallenge challenge = mfaChallengeRepository.save(new MfaChallenge(
                    UUID.randomUUID(),
                    userId,
                    prepared.transferId(),
                    bindingHash,
                    passwordEncoder.encode(demoOtpCode),
                    mfaExpiresAt
            ));
            mfaChallengeId = challenge.getId();
            status = TransferStatus.AWAITING_MFA;
        } else {
            AccountHold hold = ledgerPostingService.placeHold(
                    prepared.source().getId(),
                    prepared.transferId(),
                    prepared.amountMinor(),
                    prepared.currency(),
                    "COMPLIANCE_HOLD",
                    null
            );
            holdId = hold.getId();
            status = TransferStatus.HELD_FOR_REVIEW;
        }

        Transfer transfer = transferRepository.save(new Transfer(
                prepared.transferId(),
                userId,
                prepared.source().getId(),
                prepared.recipient().getId(),
                prepared.amountMinor(),
                prepared.currency(),
                prepared.category(),
                prepared.description(),
                status,
                band,
                risk.riskScore(),
                journalEntryId,
                holdId,
                mfaChallengeId,
                correlationId
        ));

        if (status == TransferStatus.HELD_FOR_REVIEW) {
            ComplianceCase complianceCase = complianceCaseRepository.save(new ComplianceCase(
                    UUID.randomUUID(),
                    transfer.getId(),
                    risk.assessmentId()
            ));
            outboxService.enqueue(
                    "ComplianceCase",
                    complianceCase.getId(),
                    "ComplianceCaseCreated",
                    buildTransferEventPayload(transfer, prepared.recipient().getOwnerUserId(), complianceCase.getId())
            );
            outboxService.enqueue(
                    "Transfer",
                    transfer.getId(),
                    "TransferHeld",
                    buildTransferEventPayload(transfer, prepared.recipient().getOwnerUserId(), complianceCase.getId())
            );
        } else if (status == TransferStatus.AWAITING_MFA) {
            outboxService.enqueue(
                    "Transfer",
                    transfer.getId(),
                    "TransferAwaitingMfa",
                    buildTransferEventPayload(transfer, prepared.recipient().getOwnerUserId(), null)
            );
        } else {
            outboxService.enqueue(
                    "Transfer",
                    transfer.getId(),
                    "TransferPosted",
                    buildTransferEventPayload(transfer, prepared.recipient().getOwnerUserId(), null)
            );
        }

        auditService.record(
                userId,
                role,
                ipAddress,
                "TRANSFER_" + status.name(),
                "Transfer",
                transfer.getId().toString(),
                null,
                Map.of(
                        "amountMinor", transfer.getAmountMinor(),
                        "currency", transfer.getCurrency(),
                        "riskBand", band.name(),
                        "riskScore", risk.riskScore(),
                        "status", status.name()
                )
        );

        metrics.recordTransferOutcome(status, band);
        return toResponse(transfer, prepared.recipient().getAccountNumber(), risk, mfaExpiresAt, demoOtpCode);
    }

    /**
     * Verifies a cryptographically bound step-up OTP challenge.
     * Uses {@code noRollbackFor} so failed attempt counters and 3rd-attempt lockouts commit cleanly.
     */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public TransferResponse verifyStepUpMfa(UUID userId, UUID transferId, String otpCode, String ipAddress) {
        rateLimitService.checkLimit("mfa:verify:" + userId, 20, 60);

        Transfer transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transfer not found"));
        if (!userId.equals(transfer.getInitiatorUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to transfer");
        }
        if (transfer.getStatus() != TransferStatus.AWAITING_MFA || transfer.getMfaChallengeId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Transfer is not awaiting MFA");
        }

        MfaChallenge challenge = mfaChallengeRepository.findByIdForUpdate(transfer.getMfaChallengeId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "MFA challenge not found"));

        Instant now = Instant.now();
        if (challenge.getStatus() != MfaChallengeStatus.PENDING) {
            throw new ResponseStatusException(HttpStatus.LOCKED, "MFA challenge is no longer active");
        }

        String expectedBinding = computeMfaBindingHash(
                userId,
                transfer.getId(),
                transfer.getAmountMinor(),
                transfer.getRecipientAccountId()
        );
        if (!expectedBinding.equals(challenge.getBindingHash())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "MFA challenge binding mismatch");
        }

        AccountMeta recipient = accountRepository.findMetaById(transfer.getRecipientAccountId()).orElseThrow();

        if (challenge.isExpired(now)) {
            challenge.markExpired();
            mfaChallengeRepository.save(challenge);
            ledgerPostingService.releaseHold(transfer.getHoldId());
            transfer.markExpired();
            transferRepository.save(transfer);
            outboxService.enqueue(
                    "Transfer",
                    transfer.getId(),
                    "TransferExpired",
                    buildTransferEventPayload(transfer, recipient.getOwnerUserId(), null)
            );
            throw new ResponseStatusException(HttpStatus.GONE, "Step-up MFA challenge expired");
        }

        if (!passwordEncoder.matches(otpCode, challenge.getOtpHash())) {
            int attempts = challenge.recordFailedAttempt();
            mfaChallengeRepository.save(challenge);
            if (challenge.getStatus() == MfaChallengeStatus.LOCKED) {
                ledgerPostingService.releaseHold(transfer.getHoldId());
                transfer.markRejected();
                transferRepository.save(transfer);
                outboxService.enqueue(
                        "Transfer",
                        transfer.getId(),
                        "TransferRejected",
                        buildTransferEventPayload(transfer, recipient.getOwnerUserId(), null)
                );
                auditService.record(
                        userId,
                        "CUSTOMER",
                        ipAddress,
                        "MFA_CHALLENGE_LOCKED",
                        "Transfer",
                        transfer.getId().toString(),
                        null,
                        Map.of("attempts", attempts)
                );
                throw new ResponseStatusException(
                        HttpStatus.LOCKED,
                        "Too many invalid OTP attempts; transfer cancelled and hold released"
                );
            }
            throw new ResponseStatusException(
                    HttpStatus.UNAUTHORIZED,
                    "Invalid OTP code (" + (3 - attempts) + " attempts remaining)"
            );
        }

        challenge.markVerified();
        mfaChallengeRepository.save(challenge);

        JournalEntry entry = ledgerPostingService.captureHoldAndPost(
                transfer.getHoldId(),
                transfer.getRecipientAccountId(),
                "TRANSFER",
                transfer.getId(),
                transfer.getDescription()
        );
        transfer.markPosted(entry.getId());
        transferRepository.save(transfer);

        outboxService.enqueue(
                "Transfer",
                transfer.getId(),
                "TransferPosted",
                buildTransferEventPayload(transfer, recipient.getOwnerUserId(), null)
        );
        auditService.record(
                userId,
                "CUSTOMER",
                ipAddress,
                "TRANSFER_MFA_VERIFIED",
                "Transfer",
                transfer.getId().toString(),
                null,
                Map.of("journalEntryId", entry.getId().toString())
        );

        return new TransferResponse(
                transfer.getId(),
                transfer.getSourceAccountId(),
                transfer.getRecipientAccountId(),
                recipient.getAccountNumber(),
                transfer.getAmountMinor(),
                transfer.getCurrency(),
                transfer.getCategory(),
                transfer.getDescription(),
                transfer.getStatus(),
                transfer.getRiskBand(),
                transfer.getRiskScore(),
                null,
                0L,
                List.of(),
                transfer.getJournalEntryId(),
                transfer.getHoldId(),
                transfer.getMfaChallengeId(),
                challenge.getExpiresAt(),
                null,
                transfer.getCreatedAt(),
                transfer.getUpdatedAt()
        );
    }

    @Transactional(readOnly = true)
    public List<TransferResponse> listCustomerTransfers(UUID userId, int limit) {
        int bounded = Math.clamp(limit, 1, 100);
        return transferRepository.findRecentByInitiator(userId, PageRequest.of(0, bounded)).stream()
                .map(t -> {
                    String recipientNumber = accountRepository.findMetaById(t.getRecipientAccountId())
                            .map(AccountMeta::getAccountNumber)
                            .orElse("");
                    Instant expiresAt = t.getMfaChallengeId() != null
                            ? mfaChallengeRepository.findById(t.getMfaChallengeId())
                                    .map(MfaChallenge::getExpiresAt)
                                    .orElse(null)
                            : null;
                    return new TransferResponse(
                            t.getId(),
                            t.getSourceAccountId(),
                            t.getRecipientAccountId(),
                            recipientNumber,
                            t.getAmountMinor(),
                            t.getCurrency(),
                            t.getCategory(),
                            t.getDescription(),
                            t.getStatus(),
                            t.getRiskBand(),
                            t.getRiskScore(),
                            null,
                            0L,
                            List.of(),
                            t.getJournalEntryId(),
                            t.getHoldId(),
                            t.getMfaChallengeId(),
                            expiresAt,
                            null,
                            t.getCreatedAt(),
                            t.getUpdatedAt()
                    );
                })
                .toList();
    }

    private AccountMeta resolveRecipientMeta(CreateTransferRequest request) {
        if (request.recipientAccountId() != null) {
            return accountRepository.findMetaById(request.recipientAccountId())
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Recipient account not found"));
        }
        if (request.recipientAccountNumber() != null && !request.recipientAccountNumber().isBlank()) {
            Account acct = accountRepository.findByAccountNumber(request.recipientAccountNumber().trim())
                    .orElseThrow(() -> new ResponseStatusException(
                            HttpStatus.NOT_FOUND,
                            "Recipient account number not found"
                    ));
            return accountRepository.findMetaById(acct.getId()).orElseThrow();
        }
        throw new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                "Either recipientAccountId or recipientAccountNumber is required"
        );
    }

    public static String computeMfaBindingHash(
            UUID userId,
            UUID transferId,
            long amountMinor,
            UUID recipientAccountId
    ) {
        return JwtService.sha256Hex(userId + ":" + transferId + ":" + amountMinor + ":" + recipientAccountId);
    }

    private static String generateSixDigitOtp() {
        int code = 100_000 + SECURE_RANDOM.nextInt(900_000);
        return String.valueOf(code);
    }

    private static Map<String, Object> buildTransferEventPayload(
            Transfer transfer,
            UUID recipientUserId,
            UUID complianceCaseId
    ) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("transferId", transfer.getId().toString());
        payload.put("initiatorUserId", transfer.getInitiatorUserId().toString());
        payload.put("sourceAccountId", transfer.getSourceAccountId().toString());
        payload.put("recipientAccountId", transfer.getRecipientAccountId().toString());
        if (recipientUserId != null) {
            payload.put("recipientUserId", recipientUserId.toString());
        }
        payload.put("amountMinor", transfer.getAmountMinor());
        payload.put("currency", transfer.getCurrency());
        payload.put("status", transfer.getStatus().name());
        payload.put("riskBand", transfer.getRiskBand().name());
        payload.put("riskScore", transfer.getRiskScore());
        if (complianceCaseId != null) {
            payload.put("complianceCaseId", complianceCaseId.toString());
        }
        return payload;
    }

    private static TransferResponse toResponse(
            Transfer transfer,
            String recipientNumber,
            RiskEvaluationResult risk,
            Instant mfaExpiresAt,
            String demoOtpCode
    ) {
        return new TransferResponse(
                transfer.getId(),
                transfer.getSourceAccountId(),
                transfer.getRecipientAccountId(),
                recipientNumber,
                transfer.getAmountMinor(),
                transfer.getCurrency(),
                transfer.getCategory(),
                transfer.getDescription(),
                transfer.getStatus(),
                transfer.getRiskBand(),
                transfer.getRiskScore(),
                risk.engine(),
                risk.latencyMicros(),
                risk.reasonCodes(),
                transfer.getJournalEntryId(),
                transfer.getHoldId(),
                transfer.getMfaChallengeId(),
                mfaExpiresAt,
                demoOtpCode,
                transfer.getCreatedAt(),
                transfer.getUpdatedAt()
        );
    }
}
