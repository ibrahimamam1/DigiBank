package com.digibank.demo;

import com.digibank.accounts.service.VirtualCardService;
import com.digibank.accounts.web.AccountDtos.IssueCardRequest;
import com.digibank.analytics.service.AnalyticsEngineService;
import com.digibank.compliance.domain.ComplianceCase;
import com.digibank.compliance.repository.ComplianceCaseRepository;
import com.digibank.compliance.service.ReconciliationService;
import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.repository.UserRepository;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.domain.AccountHold;
import com.digibank.ledger.domain.AccountType;
import com.digibank.ledger.domain.JournalEntry;
import com.digibank.ledger.domain.LedgerDirection;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.service.LedgerPostingService;
import com.digibank.ledger.service.LedgerPostingService.PostingLeg;
import com.digibank.risk.domain.InferenceEngineType;
import com.digibank.risk.domain.RiskAssessment;
import com.digibank.risk.domain.RiskBand;
import com.digibank.risk.repository.RiskAssessmentRepository;
import com.digibank.risk.service.VelocityService;
import com.digibank.transfers.domain.Transfer;
import com.digibank.transfers.domain.TransferStatus;
import com.digibank.transfers.repository.TransferRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

/**
 * Idempotent startup demo seeder populating realistic 90-day customer accounts,
 * recurring bills, spend anomalies, virtual cards, and pre-flagged compliance cases.
 */
@Component
@ConditionalOnProperty(name = "app.demo.seed-on-startup", havingValue = "true", matchIfMissing = true)
public class DemoDataSeeder implements ApplicationRunner {

    private static final Logger LOG = LoggerFactory.getLogger(DemoDataSeeder.class);

    public static final String ALICE_EMAIL = "alice@digibank.demo";
    public static final String OFFICER_EMAIL = "officer@digibank.demo";
    public static final String ADMIN_EMAIL = "admin@digibank.demo";

    private final UserRepository userRepository;
    private final AccountRepository accountRepository;
    private final TransferRepository transferRepository;
    private final RiskAssessmentRepository riskAssessmentRepository;
    private final ComplianceCaseRepository complianceCaseRepository;
    private final LedgerPostingService ledgerPostingService;
    private final VirtualCardService virtualCardService;
    private final VelocityService velocityService;
    private final AnalyticsEngineService analyticsService;
    private final ReconciliationService reconciliationService;
    private final PasswordEncoder passwordEncoder;
    private final JdbcTemplate jdbcTemplate;

    public DemoDataSeeder(
            UserRepository userRepository,
            AccountRepository accountRepository,
            TransferRepository transferRepository,
            RiskAssessmentRepository riskAssessmentRepository,
            ComplianceCaseRepository complianceCaseRepository,
            LedgerPostingService ledgerPostingService,
            VirtualCardService virtualCardService,
            VelocityService velocityService,
            AnalyticsEngineService analyticsService,
            ReconciliationService reconciliationService,
            PasswordEncoder passwordEncoder,
            JdbcTemplate jdbcTemplate
    ) {
        this.userRepository = userRepository;
        this.accountRepository = accountRepository;
        this.transferRepository = transferRepository;
        this.riskAssessmentRepository = riskAssessmentRepository;
        this.complianceCaseRepository = complianceCaseRepository;
        this.ledgerPostingService = ledgerPostingService;
        this.virtualCardService = virtualCardService;
        this.velocityService = velocityService;
        this.analyticsService = analyticsService;
        this.reconciliationService = reconciliationService;
        this.passwordEncoder = passwordEncoder;
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public void run(ApplicationArguments args) {
        if (userRepository.existsByEmailIgnoreCase(ALICE_EMAIL)) {
            return;
        }
        LOG.info("Seeding DigiBank 90-day demo dataset...");

        User alice = createUser(ALICE_EMAIL, "Customer!123", "Alice Vance", UserRole.CUSTOMER);
        User bob = createUser("bob@digibank.demo", "Customer!123", "Bob Mercer", UserRole.CUSTOMER);
        User landlord = createUser("landlord@digibank.demo", "Customer!123", "Oakwood Properties", UserRole.CUSTOMER);
        User merchant = createUser("merchant@digibank.demo", "Customer!123", "Metro Merchants", UserRole.CUSTOMER);
        User mule = createUser("mule@digibank.demo", "Customer!123", "Offshore Clearing Hub", UserRole.CUSTOMER);
        createUser(OFFICER_EMAIL, "Officer!123", "Elena Rostova", UserRole.COMPLIANCE_OFFICER);
        createUser(ADMIN_EMAIL, "Admin!123", "Marcus Chen", UserRole.ADMIN);

        Account aliceChecking = createAccount(alice.getId(), "CHK-DEMO-1001", AccountType.CHECKING, 90);
        Account aliceSavings = createAccount(alice.getId(), "SAV-DEMO-2001", AccountType.SAVINGS, 90);
        Account bobChecking = createAccount(bob.getId(), "CHK-DEMO-3001", AccountType.CHECKING, 120);
        Account landlordAcct = createAccount(landlord.getId(), "CHK-RENT-4001", AccountType.CHECKING, 365);
        Account merchantAcct = createAccount(merchant.getId(), "CHK-MRCH-5001", AccountType.CHECKING, 365);
        Account muleAcct = createAccount(mule.getId(), "CHK-MULE-9001", AccountType.CHECKING, 3);

        virtualCardService.issueCard(alice.getId(), new IssueCardRequest(aliceChecking.getId(), 250_000L), "127.0.0.1");

        Account extClearing = accountRepository.findByAccountCategoryAndAccountTypeAndCurrency(
                        AccountCategory.INTERNAL, AccountType.EXTERNAL_CLEARING_ASSET, "XAF")
                .orElseThrow();

        // Biweekly payroll deposits over 90 days (+320,000 XAF each) + initial Savings funding
        int[] payrollDaysAgo = {84, 70, 56, 42, 28, 14};
        for (int daysAgo : payrollDaysAgo) {
            postHistoricalDeposit(extClearing.getId(), aliceChecking.getId(), 320_000L,
                    "Acme Corp Payroll Direct Deposit", daysAgo);
        }
        postHistoricalDeposit(extClearing.getId(), aliceSavings.getId(), 1_450_000L, "Savings Reserve Transfer", 60);
        postHistoricalDeposit(extClearing.getId(), bobChecking.getId(), 650_000L, "Bob Initial Funding", 60);

        // Monthly recurring bills (Rent & Utilities)
        for (int daysAgo : new int[]{65, 35, 5}) {
            postHistoricalTransfer(alice.getId(), aliceChecking.getId(), landlordAcct.getId(),
                    145_000L, "RENT", "Oakwood Properties Rent", daysAgo);
        }
        for (int daysAgo : new int[]{62, 32, 2}) {
            postHistoricalTransfer(alice.getId(), aliceChecking.getId(), merchantAcct.getId(),
                    13_500L, "UTILITIES", "Pacific Grid Electric", daysAgo);
        }

        // Normal baseline DINING / GROCERIES + 2 statistical spend anomalies
        long[] dining = {2_400L, 2_850L, 3_100L, 2_600L, 2_950L, 3_300L, 2_750L, 2_500L};
        for (int i = 0; i < dining.length; i++) {
            postHistoricalTransfer(alice.getId(), aliceChecking.getId(), merchantAcct.getId(),
                    dining[i], "DINING", "Corner Bistro #" + (i + 1), 50 - i * 5);
        }
        postHistoricalTransfer(alice.getId(), aliceChecking.getId(), merchantAcct.getId(),
                46_500L, "DINING", "Executive Tasting Gala", 3);
        postHistoricalTransfer(alice.getId(), aliceChecking.getId(), merchantAcct.getId(),
                5_200L, "GROCERIES", "Fresh Market #1", 40);
        postHistoricalTransfer(alice.getId(), aliceChecking.getId(), merchantAcct.getId(),
                5_600L, "GROCERIES", "Fresh Market #2", 25);
        postHistoricalTransfer(alice.getId(), aliceChecking.getId(), merchantAcct.getId(),
                5_400L, "GROCERIES", "Fresh Market #3", 12);
        postHistoricalTransfer(alice.getId(), aliceChecking.getId(), merchantAcct.getId(),
                39_000L, "GROCERIES", "Bulk Catering Supply", 6);

        // Seed known beneficiary relationships in Redis velocity so routine Bob/Merchant transfers score LOW
        long threeDaysAgoMs = Instant.now().minus(3, ChronoUnit.DAYS).toEpochMilli();
        velocityService.recordCommittedTransfer(aliceChecking.getId(), bobChecking.getId(), UUID.randomUUID(), 12_000L, threeDaysAgoMs);
        velocityService.recordCommittedTransfer(aliceChecking.getId(), landlordAcct.getId(), UUID.randomUUID(), 145_000L, threeDaysAgoMs);
        velocityService.recordCommittedTransfer(aliceChecking.getId(), merchantAcct.getId(), UUID.randomUUID(), 13_500L, threeDaysAgoMs);

        // Seed 4 pre-flagged HIGH-risk Compliance Cases ready for immediate officer review
        seedFlaggedCase(alice.getId(), aliceChecking.getId(), muleAcct.getId(), 185_000L,
                "Nocturnal Offshore Wire", 0.91,
                List.of(
                        Map.of("feature", "device_ip_mismatch", "label", "New Device / IP Mismatch", "impact", 0.42, "value", 1.0, "baselineMean", 0.09),
                        Map.of("feature", "is_new_beneficiary", "label", "First-Time Beneficiary", "impact", 0.28, "value", 1.0, "baselineMean", 0.26),
                        Map.of("feature", "beneficiary_fanin_24h", "label", "Beneficiary 24h Inbound Fan-In", "impact", 0.19, "value", 8.0, "baselineMean", 0.94)
                ));
        seedFlaggedCase(bob.getId(), bobChecking.getId(), muleAcct.getId(), 140_000L,
                "Rapid Velocity Burst", 0.87,
                List.of(
                        Map.of("feature", "outflow_10m_usd", "label", "10-Minute Cumulative Outflow", "impact", 0.39, "value", 2400.0, "baselineMean", 93.5),
                        Map.of("feature", "tx_count_10m", "label", "10-Minute Velocity Count", "impact", 0.24, "value", 4.0, "baselineMean", 0.28),
                        Map.of("feature", "is_new_beneficiary", "label", "First-Time Beneficiary", "impact", 0.17, "value", 1.0, "baselineMean", 0.26)
                ));
        seedFlaggedCase(bob.getId(), bobChecking.getId(), merchantAcct.getId(), 95_000L,
                "Structuring Round Amount", 0.79,
                List.of(
                        Map.of("feature", "amount_to_avg30d_ratio", "label", "Ratio vs 30d Average", "impact", 0.31, "value", 5.2, "baselineMean", 1.48),
                        Map.of("feature", "hour_cos", "label", "Nocturnal Window Indicator", "impact", 0.22, "value", 0.96, "baselineMean", -0.37)
                ));
        seedFlaggedCase(alice.getId(), aliceChecking.getId(), muleAcct.getId(), 125_000L,
                "Mule Fan-In Alert", 0.83,
                List.of(
                        Map.of("feature", "beneficiary_fanin_24h", "label", "Beneficiary 24h Inbound Fan-In", "impact", 0.37, "value", 11.0, "baselineMean", 0.94),
                        Map.of("feature", "outflow_to_avail_ratio", "label", "Share of Available Balance", "impact", 0.21, "value", 0.45, "baselineMean", 0.26)
                ));

        analyticsService.recomputeForAccount(aliceChecking.getId());
        analyticsService.recomputeForAccount(aliceSavings.getId());
        reconciliationService.runScheduledSweep();
        LOG.info("DigiBank demo dataset seeded successfully.");
    }

    private User createUser(String email, String rawPassword, String fullName, UserRole role) {
        return userRepository.save(new User(
                UUID.randomUUID(),
                email,
                passwordEncoder.encode(rawPassword),
                fullName,
                role
        ));
    }

    private Account createAccount(UUID ownerId, String number, AccountType type, int ageDays) {
        Account saved = accountRepository.save(new Account(
                UUID.randomUUID(),
                ownerId,
                number,
                AccountCategory.CUSTOMER,
                type,
                "XAF"
        ));
        jdbcTemplate.update(
                "UPDATE accounts SET created_at = ? WHERE id = ?",
                Timestamp.from(Instant.now().minus(ageDays, ChronoUnit.DAYS)),
                saved.getId()
        );
        return saved;
    }

    private void postHistoricalDeposit(UUID clearingId, UUID targetId, long amountMinor, String desc, int daysAgo) {
        JournalEntry entry = ledgerPostingService.postBalancedEntry(
                "DEPOSIT",
                targetId,
                desc,
                null,
                List.of(
                        new PostingLeg(clearingId, LedgerDirection.DEBIT, amountMinor, "XAF"),
                        new PostingLeg(targetId, LedgerDirection.CREDIT, amountMinor, "XAF")
                )
        );
        backdateJournalAndLines(entry.getId(), Instant.now().minus(daysAgo, ChronoUnit.DAYS));
    }

    private void postHistoricalTransfer(
            UUID userId,
            UUID srcId,
            UUID dstId,
            long amountMinor,
            String category,
            String desc,
            int daysAgo
    ) {
        UUID transferId = UUID.randomUUID();
        JournalEntry entry = ledgerPostingService.transferBetweenAccounts(
                srcId, dstId, amountMinor, "XAF", transferId, "TRANSFER", desc
        );
        Instant ts = Instant.now().minus(daysAgo, ChronoUnit.DAYS);
        transferRepository.save(new Transfer(
                transferId, userId, srcId, dstId, amountMinor, "XAF", category, desc,
                TransferStatus.POSTED, RiskBand.LOW, 0.03, entry.getId(), null, null, "demo-seed"
        ));
        jdbcTemplate.update("UPDATE transfers SET created_at = ?, updated_at = ? WHERE id = ?",
                Timestamp.from(ts), Timestamp.from(ts), transferId);
        backdateJournalAndLines(entry.getId(), ts);
    }

    private void seedFlaggedCase(
            UUID userId,
            UUID srcId,
            UUID dstId,
            long amountMinor,
            String desc,
            double score,
            List<Map<String, Object>> reasons
    ) {
        UUID transferId = UUID.randomUUID();
        AccountHold hold = ledgerPostingService.placeHold(
                srcId, transferId, amountMinor, "XAF", "COMPLIANCE_HOLD", null
        );
        Transfer transfer = transferRepository.save(new Transfer(
                transferId, userId, srcId, dstId, amountMinor, "XAF", "TRANSFER", desc,
                TransferStatus.HELD_FOR_REVIEW, RiskBand.HIGH, score, null, hold.getId(), null, "demo-seed"
        ));
        RiskAssessment assessment = riskAssessmentRepository.save(new RiskAssessment(
                UUID.randomUUID(),
                transfer.getId(),
                srcId,
                "fraud-lgbm-v1",
                1,
                score,
                RiskBand.HIGH,
                InferenceEngineType.ONNX_RUNTIME,
                420L,
                Map.of("amount_usd", amountMinor / 100.0, "is_new_beneficiary", 1.0),
                reasons
        ));
        complianceCaseRepository.save(new ComplianceCase(UUID.randomUUID(), transfer.getId(), assessment.getId()));
    }

    private void backdateJournalAndLines(UUID journalEntryId, Instant ts) {
        Timestamp sqlTs = Timestamp.from(ts);
        jdbcTemplate.execute("ALTER TABLE journal_entries DISABLE TRIGGER trg_journal_entries_immutable");
        jdbcTemplate.execute("ALTER TABLE ledger_lines DISABLE TRIGGER trg_ledger_lines_immutable");
        jdbcTemplate.update("UPDATE journal_entries SET created_at = ? WHERE id = ?", sqlTs, journalEntryId);
        jdbcTemplate.update("UPDATE ledger_lines SET created_at = ? WHERE journal_entry_id = ?", sqlTs, journalEntryId);
        jdbcTemplate.execute("ALTER TABLE ledger_lines ENABLE TRIGGER trg_ledger_lines_immutable");
        jdbcTemplate.execute("ALTER TABLE journal_entries ENABLE TRIGGER trg_journal_entries_immutable");
    }
}
