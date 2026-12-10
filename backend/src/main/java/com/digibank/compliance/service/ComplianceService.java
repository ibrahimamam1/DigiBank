package com.digibank.compliance.service;

import com.digibank.audit.domain.AuditLog;
import com.digibank.audit.repository.AuditLogRepository;
import com.digibank.audit.service.AuditService;
import com.digibank.compliance.domain.ComplianceCase;
import com.digibank.compliance.domain.ComplianceCaseStatus;
import com.digibank.compliance.repository.ComplianceCaseRepository;
import com.digibank.compliance.web.ComplianceDtos.CaseDecisionRequest;
import com.digibank.compliance.web.ComplianceDtos.ComplianceCaseDetail;
import com.digibank.compliance.web.ComplianceDtos.ComplianceCaseSummary;
import com.digibank.compliance.web.ComplianceDtos.InspectorAuditEntry;
import com.digibank.compliance.web.ComplianceDtos.InspectorJournalEntry;
import com.digibank.compliance.web.ComplianceDtos.InspectorLedgerLeg;
import com.digibank.compliance.web.ComplianceDtos.LinkedEntitySummary;
import com.digibank.compliance.web.ComplianceDtos.ReversalRequest;
import com.digibank.events.service.OutboxService;
import com.digibank.identity.domain.User;
import com.digibank.identity.repository.UserRepository;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.JournalEntry;
import com.digibank.ledger.domain.LedgerLine;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.repository.AccountRepository.AccountMeta;
import com.digibank.ledger.repository.JournalEntryRepository;
import com.digibank.ledger.repository.LedgerLineRepository;
import com.digibank.ledger.service.LedgerPostingService;
import com.digibank.risk.domain.RiskAssessment;
import com.digibank.risk.repository.RiskAssessmentRepository;
import com.digibank.transfers.domain.Transfer;
import com.digibank.transfers.domain.TransferStatus;
import com.digibank.transfers.repository.TransferRepository;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Orchestrates fraud case inspection, optimistic-locked analyst verdicts,
 * compensating post-settlement reversals, and double-entry ledger inspection.
 */
@Service
public class ComplianceService {

    private final ComplianceCaseRepository caseRepository;
    private final TransferRepository transferRepository;
    private final RiskAssessmentRepository riskAssessmentRepository;
    private final AccountRepository accountRepository;
    private final UserRepository userRepository;
    private final JournalEntryRepository journalEntryRepository;
    private final LedgerLineRepository ledgerLineRepository;
    private final AuditLogRepository auditLogRepository;
    private final LedgerPostingService ledgerPostingService;
    private final OutboxService outboxService;
    private final AuditService auditService;
    private final JdbcTemplate jdbcTemplate;

    public ComplianceService(
            ComplianceCaseRepository caseRepository,
            TransferRepository transferRepository,
            RiskAssessmentRepository riskAssessmentRepository,
            AccountRepository accountRepository,
            UserRepository userRepository,
            JournalEntryRepository journalEntryRepository,
            LedgerLineRepository ledgerLineRepository,
            AuditLogRepository auditLogRepository,
            LedgerPostingService ledgerPostingService,
            OutboxService outboxService,
            AuditService auditService,
            JdbcTemplate jdbcTemplate
    ) {
        this.caseRepository = caseRepository;
        this.transferRepository = transferRepository;
        this.riskAssessmentRepository = riskAssessmentRepository;
        this.accountRepository = accountRepository;
        this.userRepository = userRepository;
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerLineRepository = ledgerLineRepository;
        this.auditLogRepository = auditLogRepository;
        this.ledgerPostingService = ledgerPostingService;
        this.outboxService = outboxService;
        this.auditService = auditService;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Transactional(readOnly = true)
    public List<ComplianceCaseSummary> listCases(ComplianceCaseStatus statusFilter) {
        List<ComplianceCase> cases = statusFilter != null
                ? caseRepository.findTop100ByStatusOrderByCreatedAtDesc(statusFilter)
                : caseRepository.findTop100ByOrderByCreatedAtDesc();

        return cases.stream()
                .map(c -> {
                    Transfer t = transferRepository.findById(c.getTransferId()).orElse(null);
                    RiskAssessment ra = riskAssessmentRepository.findById(c.getRiskAssessmentId()).orElse(null);
                    String srcNum = t != null
                            ? accountRepository.findMetaById(t.getSourceAccountId())
                                    .map(AccountMeta::getAccountNumber)
                                    .orElse("")
                            : "";
                    String dstNum = t != null
                            ? accountRepository.findMetaById(t.getRecipientAccountId())
                                    .map(AccountMeta::getAccountNumber)
                                    .orElse("")
                            : "";
                    String senderEmail = t != null
                            ? userRepository.findById(t.getInitiatorUserId()).map(User::getEmail).orElse("")
                            : "";
                    return new ComplianceCaseSummary(
                            c.getId(),
                            c.getTransferId(),
                            c.getStatus(),
                            c.getVersion(),
                            t != null ? t.getAmountMinor() : 0L,
                            t != null ? t.getCurrency() : "USD",
                            srcNum,
                            dstNum,
                            senderEmail,
                            ra != null ? ra.getRiskScore() : (t != null ? t.getRiskScore() : 0.0),
                            ra != null ? ra.getDecisionBand() : (t != null ? t.getRiskBand() : null),
                            ra != null ? ra.getInferenceEngine() : null,
                            c.getCreatedAt(),
                            c.getResolvedAt()
                    );
                })
                .toList();
    }

    @Transactional(readOnly = true)
    public ComplianceCaseDetail getCaseDetail(UUID caseId) {
        ComplianceCase c = caseRepository.findById(caseId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Compliance case not found"));
        Transfer t = transferRepository.findById(c.getTransferId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Linked transfer not found"));
        RiskAssessment ra = riskAssessmentRepository.findById(c.getRiskAssessmentId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Risk assessment not found"));

        AccountMeta src = accountRepository.findMetaById(t.getSourceAccountId()).orElse(null);
        AccountMeta dst = accountRepository.findMetaById(t.getRecipientAccountId()).orElse(null);
        User sender = userRepository.findById(t.getInitiatorUserId()).orElse(null);

        LinkedEntitySummary linked = computeLinkedEntities(t);

        return new ComplianceCaseDetail(
                c.getId(),
                c.getStatus(),
                c.getVersion(),
                c.getVerdictRationale(),
                c.getAssignedOfficerId(),
                c.getResolvedAt(),
                t.getId(),
                t.getStatus(),
                t.getAmountMinor(),
                t.getCurrency(),
                t.getCategory(),
                t.getDescription(),
                src != null ? src.getAccountNumber() : "",
                dst != null ? dst.getAccountNumber() : "",
                sender != null ? sender.getEmail() : "",
                sender != null ? sender.getFullName() : "",
                t.getJournalEntryId(),
                ra.getRiskScore(),
                ra.getDecisionBand(),
                ra.getInferenceEngine(),
                ra.getInferenceLatencyMicros(),
                ra.getModelVersion(),
                ra.getRuleVersion(),
                ra.getReasonCodes(),
                ra.getFeatureSnapshot(),
                linked,
                c.getCreatedAt()
        );
    }

    @Transactional
    public ComplianceCaseDetail executeDecision(
            UUID caseId,
            UUID officerId,
            String officerRole,
            CaseDecisionRequest request,
            String ipAddress
    ) {
        if (request.verdict() != ComplianceCaseStatus.APPROVED
                && request.verdict() != ComplianceCaseStatus.REJECTED) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Verdict must be APPROVED or REJECTED");
        }

        ComplianceCase c = caseRepository.findById(caseId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Compliance case not found"));
        if (c.getStatus() != ComplianceCaseStatus.OPEN) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Compliance case has already been resolved");
        }
        if (c.getVersion() != request.version()) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Compliance case was modified concurrently by another officer"
            );
        }

        Transfer transfer = transferRepository.findById(c.getTransferId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transfer not found"));
        if (transfer.getStatus() != TransferStatus.HELD_FOR_REVIEW || transfer.getHoldId() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Transfer is no longer held for review");
        }

        AccountMeta recipient = accountRepository.findMetaById(transfer.getRecipientAccountId()).orElseThrow();
        String rationale = request.rationale().trim();
        c.resolve(request.verdict(), officerId, rationale);
        caseRepository.saveAndFlush(c);

        if (request.verdict() == ComplianceCaseStatus.APPROVED) {
            JournalEntry entry = ledgerPostingService.captureHoldAndPost(
                    transfer.getHoldId(),
                    transfer.getRecipientAccountId(),
                    "TRANSFER",
                    transfer.getId(),
                    transfer.getDescription() + " (Compliance Approved)"
            );
            transfer.markPosted(entry.getId());
            transferRepository.save(transfer);
            outboxService.enqueue(
                    "Transfer",
                    transfer.getId(),
                    "TransferPosted",
                    buildOutboxPayload(transfer, recipient.getOwnerUserId(), c.getId(), c.getStatus())
            );
        } else {
            ledgerPostingService.releaseHold(transfer.getHoldId());
            transfer.markRejected();
            transferRepository.save(transfer);
            outboxService.enqueue(
                    "Transfer",
                    transfer.getId(),
                    "TransferRejected",
                    buildOutboxPayload(transfer, recipient.getOwnerUserId(), c.getId(), c.getStatus())
            );
        }

        outboxService.enqueue(
                "ComplianceCase",
                c.getId(),
                "ComplianceCaseResolved",
                buildOutboxPayload(transfer, recipient.getOwnerUserId(), c.getId(), c.getStatus())
        );

        auditService.record(
                officerId,
                officerRole,
                ipAddress,
                "COMPLIANCE_CASE_" + request.verdict().name(),
                "ComplianceCase",
                c.getId().toString(),
                Map.of("status", "OPEN"),
                Map.of(
                        "status", c.getStatus().name(),
                        "transferId", transfer.getId().toString(),
                        "rationale", rationale
                )
        );

        return getCaseDetail(c.getId());
    }

    @Transactional
    public InspectorJournalEntry reversePostedTransfer(
            UUID transferId,
            UUID officerId,
            String officerRole,
            ReversalRequest request,
            String ipAddress
    ) {
        Transfer transfer = transferRepository.findById(transferId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Transfer not found"));
        if (transfer.getStatus() != TransferStatus.POSTED || transfer.getJournalEntryId() == null) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Only POSTED transfers can be reversed via compensating journal entry"
            );
        }

        String rationale = request.rationale().trim();
        JournalEntry reversalEntry = ledgerPostingService.reverseJournalEntry(
                transfer.getJournalEntryId(),
                transfer.getId(),
                "Reversal of transfer " + transfer.getId().toString().substring(0, 8) + ": " + rationale
        );
        transfer.markReversed();
        transferRepository.save(transfer);

        AccountMeta recipient = accountRepository.findMetaById(transfer.getRecipientAccountId()).orElse(null);
        outboxService.enqueue(
                "Transfer",
                transfer.getId(),
                "TransferReversed",
                buildOutboxPayload(
                        transfer,
                        recipient != null ? recipient.getOwnerUserId() : null,
                        null,
                        null
                )
        );

        auditService.record(
                officerId,
                officerRole,
                ipAddress,
                "TRANSFER_REVERSED",
                "Transfer",
                transfer.getId().toString(),
                Map.of("status", "POSTED", "originalJournalEntryId", transfer.getJournalEntryId().toString()),
                Map.of(
                        "status", "REVERSED",
                        "reversalJournalEntryId", reversalEntry.getId().toString(),
                        "rationale", rationale
                )
        );

        return buildInspectorEntry(reversalEntry);
    }

    @Transactional(readOnly = true)
    public List<InspectorJournalEntry> searchLedger(String query) {
        List<JournalEntry> entries = new ArrayList<>();
        String q = query != null ? query.trim() : "";
        if (q.isEmpty()) {
            entries.addAll(journalEntryRepository
                    .findAll(PageRequest.of(0, 25, Sort.by(Sort.Direction.DESC, "createdAt")))
                    .getContent());
        } else {
            UUID parsedUuid = tryParseUuid(q);
            if (parsedUuid != null) {
                journalEntryRepository.findById(parsedUuid).ifPresent(entries::add);
                if (entries.isEmpty()) {
                    transferRepository.findById(parsedUuid).ifPresent(t -> {
                        if (t.getJournalEntryId() != null) {
                            journalEntryRepository.findById(t.getJournalEntryId()).ifPresent(entries::add);
                        }
                        List<UUID> revIds = jdbcTemplate.queryForList(
                                "SELECT id FROM journal_entries WHERE reference_id = ? ORDER BY created_at DESC",
                                UUID.class,
                                parsedUuid
                        );
                        for (UUID revId : revIds) {
                            if (entries.stream().noneMatch(e -> e.getId().equals(revId))) {
                                journalEntryRepository.findById(revId).ifPresent(entries::add);
                            }
                        }
                    });
                }
            }
            if (entries.isEmpty()) {
                Optional<Account> acct = accountRepository.findByAccountNumber(q.toUpperCase());
                if (acct.isPresent()) {
                    List<UUID> jIds = jdbcTemplate.queryForList(
                            """
                            SELECT DISTINCT journal_entry_id
                            FROM ledger_lines
                            WHERE account_id = ?
                            LIMIT 25
                            """,
                            UUID.class,
                            acct.get().getId()
                    );
                    if (!jIds.isEmpty()) {
                        entries.addAll(journalEntryRepository.findAllById(jIds));
                        entries.sort(Comparator.comparing(JournalEntry::getCreatedAt).reversed());
                    }
                }
            }
        }
        return entries.stream().map(this::buildInspectorEntry).toList();
    }

    private InspectorJournalEntry buildInspectorEntry(JournalEntry entry) {
        List<LedgerLine> lines = ledgerLineRepository.findByJournalEntryIdOrderByCreatedAtAsc(entry.getId());
        List<InspectorLedgerLeg> legs = lines.stream()
                .map(line -> {
                    AccountMeta meta = accountRepository.findMetaById(line.getAccountId()).orElse(null);
                    return new InspectorLedgerLeg(
                            line.getId(),
                            line.getAccountId(),
                            meta != null ? meta.getAccountNumber() : line.getAccountId().toString(),
                            meta != null ? meta.getAccountCategory() : null,
                            line.getDirection(),
                            line.getAmountMinor(),
                            line.getCurrency(),
                            line.getBalanceAfterMinor()
                    );
                })
                .toList();

        Transfer linkedTransfer = entry.getReferenceId() != null
                ? transferRepository.findById(entry.getReferenceId()).orElse(null)
                : null;
        List<AuditLog> audits = linkedTransfer != null
                ? auditLogRepository.findTop50ByEntityTypeAndEntityIdOrderByCreatedAtDesc(
                        "Transfer",
                        linkedTransfer.getId().toString()
                )
                : List.of();
        List<InspectorAuditEntry> auditEntries = audits.stream()
                .map(a -> new InspectorAuditEntry(
                        a.getId(),
                        a.getActionType(),
                        a.getActorRole(),
                        a.getCorrelationId(),
                        a.getAfterState(),
                        a.getCreatedAt()
                ))
                .toList();

        return new InspectorJournalEntry(
                entry.getId(),
                entry.getReferenceType(),
                entry.getReferenceId(),
                entry.getDescription(),
                entry.getReversesEntryId(),
                linkedTransfer != null ? linkedTransfer.getId() : null,
                linkedTransfer != null ? linkedTransfer.getStatus() : null,
                entry.getCreatedAt(),
                legs,
                auditEntries
        );
    }

    private LinkedEntitySummary computeLinkedEntities(Transfer t) {
        Long pairCount = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM transfers
                WHERE source_account_id = ? AND recipient_account_id = ? AND id <> ?
                """,
                Long.class,
                t.getSourceAccountId(),
                t.getRecipientAccountId(),
                t.getId()
        );
        Long distinctSenders = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(DISTINCT source_account_id) FROM transfers
                WHERE recipient_account_id = ? AND created_at >= NOW() - INTERVAL '30 days'
                """,
                Long.class,
                t.getRecipientAccountId()
        );
        Map<String, Object> velRow = jdbcTemplate.queryForMap(
                """
                SELECT COUNT(*) AS cnt, COALESCE(SUM(amount_minor), 0) AS vol
                FROM transfers
                WHERE source_account_id = ? AND created_at >= NOW() - INTERVAL '24 hours'
                """,
                t.getSourceAccountId()
        );
        return new LinkedEntitySummary(
                pairCount != null ? pairCount : 0L,
                distinctSenders != null ? distinctSenders : 0L,
                ((Number) velRow.get("cnt")).longValue(),
                ((Number) velRow.get("vol")).longValue()
        );
    }

    private static Map<String, Object> buildOutboxPayload(
            Transfer transfer,
            UUID recipientUserId,
            UUID caseId,
            ComplianceCaseStatus caseStatus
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
        if (caseId != null) {
            payload.put("complianceCaseId", caseId.toString());
        }
        if (caseStatus != null) {
            payload.put("caseStatus", caseStatus.name());
        }
        return payload;
    }

    private static UUID tryParseUuid(String raw) {
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}
