package com.digibank.compliance.service;

import com.digibank.common.metrics.BankingMetrics;
import com.digibank.compliance.domain.ReconciliationRun;
import com.digibank.compliance.domain.ReconciliationStatus;
import com.digibank.compliance.repository.ReconciliationRunRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Executes three-tier double-entry integrity checks across journals, currencies, and materialized balances.
 */
@Service
public class ReconciliationService {

    private final JdbcTemplate jdbcTemplate;
    private final ReconciliationRunRepository repository;
    private final BankingMetrics metrics;

    public ReconciliationService(
            JdbcTemplate jdbcTemplate,
            ReconciliationRunRepository repository,
            BankingMetrics metrics
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.repository = repository;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelay = 60_000)
    @Transactional
    public ReconciliationRun runScheduledSweep() {
        return executeVerification("SCHEDULED", null);
    }

    @Transactional
    public ReconciliationRun runManualSweep(UUID officerUserId) {
        return executeVerification("MANUAL", officerUserId);
    }

    @Transactional
    public ReconciliationRun getLatestOrRun() {
        return repository.findFirstByOrderByExecutedAtDesc()
                .orElseGet(() -> executeVerification("SCHEDULED", null));
    }

    @Transactional(readOnly = true)
    public List<ReconciliationRun> listRecentRuns() {
        return repository.findTop20ByOrderByExecutedAtDesc();
    }

    private ReconciliationRun executeVerification(String triggeredBy, UUID userId) {
        Long journalCount = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM journal_entries", Long.class);
        Long unbalancedJournals = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM (
                    SELECT j.id
                    FROM journal_entries j
                    LEFT JOIN ledger_lines l ON l.journal_entry_id = j.id
                    GROUP BY j.id
                    HAVING COUNT(l.id) < 2
                        OR COALESCE(SUM(
                            CASE WHEN l.direction = 'CREDIT' THEN l.amount_minor ELSE -l.amount_minor END
                        ), 0) <> 0
                ) unbalanced
                """,
                Long.class
        );
        Long currencyImbalances = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM (
                    SELECT currency
                    FROM ledger_lines
                    GROUP BY currency
                    HAVING SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE 0 END)
                        <> SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE 0 END)
                ) curr_err
                """,
                Long.class
        );
        Long accountMismatches = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM accounts a
                LEFT JOIN (
                    SELECT account_id,
                           COALESCE(SUM(
                               CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE -amount_minor END
                           ), 0) AS ledger_sum
                    FROM ledger_lines
                    GROUP BY account_id
                ) l ON l.account_id = a.id
                WHERE a.posted_balance_minor <> COALESCE(l.ledger_sum, 0)
                """,
                Long.class
        );

        long journals = journalCount != null ? journalCount : 0L;
        long unbalanced = unbalancedJournals != null ? unbalancedJournals : 0L;
        long currencyErrs = currencyImbalances != null ? currencyImbalances : 0L;
        long acctErrs = accountMismatches != null ? accountMismatches : 0L;

        ReconciliationStatus status = (unbalanced == 0L && currencyErrs == 0L && acctErrs == 0L)
                ? ReconciliationStatus.HEALTHY
                : ReconciliationStatus.DISCREPANCY_DETECTED;

        Map<String, Object> details = Map.of(
                "tier1PerJournalZeroSum", unbalanced == 0L ? "PASS" : "FAIL",
                "tier2GlobalCurrencyParity", currencyErrs == 0L ? "PASS" : "FAIL",
                "tier3MaterializedBalanceParity", acctErrs == 0L ? "PASS" : "FAIL"
        );

        metrics.updateReconciliationDiscrepancies(unbalanced + currencyErrs + acctErrs);
        return repository.save(new ReconciliationRun(
                UUID.randomUUID(),
                triggeredBy,
                userId,
                status,
                journals,
                unbalanced,
                currencyErrs,
                acctErrs,
                details
        ));
    }
}
