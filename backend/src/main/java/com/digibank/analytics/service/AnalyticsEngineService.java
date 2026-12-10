package com.digibank.analytics.service;

import com.digibank.analytics.domain.AnomalySeverity;
import com.digibank.analytics.domain.CashflowForecast;
import com.digibank.analytics.domain.RecurringBill;
import com.digibank.analytics.domain.SpendAnomaly;
import com.digibank.analytics.repository.CashflowForecastRepository;
import com.digibank.analytics.repository.RecurringBillRepository;
import com.digibank.analytics.repository.SpendAnomalyRepository;
import com.digibank.analytics.web.AnalyticsDtos.AccountAnalyticsResponse;
import com.digibank.analytics.web.AnalyticsDtos.ForecastPoint;
import com.digibank.analytics.web.AnalyticsDtos.HistoricalBalancePoint;
import com.digibank.analytics.web.AnalyticsDtos.MonthlyStatementResponse;
import com.digibank.analytics.web.AnalyticsDtos.RecurringBillDto;
import com.digibank.analytics.web.AnalyticsDtos.SettlementDrawerResponse;
import com.digibank.analytics.web.AnalyticsDtos.SettlementLegDto;
import com.digibank.analytics.web.AnalyticsDtos.SpendAnomalyDto;
import com.digibank.analytics.web.AnalyticsDtos.StatementLineDto;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.domain.JournalEntry;
import com.digibank.ledger.domain.LedgerDirection;
import com.digibank.ledger.domain.LedgerLine;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.repository.AccountRepository.AccountMeta;
import com.digibank.ledger.repository.JournalEntryRepository;
import com.digibank.ledger.repository.LedgerLineRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Batch and on-demand statistical engine computing recurring bill clusters,
 * Modified Z-score spend anomalies, 30-day p10/p50/p90 balance forecasts,
 * and monthly statement / settlement drawer views.
 */
@Service
public class AnalyticsEngineService {

    private static final String CACHE_PREFIX = "analytics:acct:";
    private static final int HISTORY_DAYS = 60;
    private static final int FORECAST_DAYS = 30;

    private final AccountRepository accountRepository;
    private final CashflowForecastRepository forecastRepository;
    private final RecurringBillRepository recurringBillRepository;
    private final SpendAnomalyRepository spendAnomalyRepository;
    private final JournalEntryRepository journalEntryRepository;
    private final LedgerLineRepository ledgerLineRepository;
    private final JdbcTemplate jdbcTemplate;
    private final StringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;

    public AnalyticsEngineService(
            AccountRepository accountRepository,
            CashflowForecastRepository forecastRepository,
            RecurringBillRepository recurringBillRepository,
            SpendAnomalyRepository spendAnomalyRepository,
            JournalEntryRepository journalEntryRepository,
            LedgerLineRepository ledgerLineRepository,
            JdbcTemplate jdbcTemplate,
            StringRedisTemplate redisTemplate,
            JsonMapper jsonMapper
    ) {
        this.accountRepository = accountRepository;
        this.forecastRepository = forecastRepository;
        this.recurringBillRepository = recurringBillRepository;
        this.spendAnomalyRepository = spendAnomalyRepository;
        this.journalEntryRepository = journalEntryRepository;
        this.ledgerLineRepository = ledgerLineRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
    }

    private record LedgerTxRow(
            UUID lineId,
            LedgerDirection direction,
            long amountMinor,
            Instant occurredAt,
            String referenceType,
            String description,
            String category,
            UUID recipientAccountId
    ) {
        LocalDate dateUtc() {
            return occurredAt.atZone(ZoneOffset.UTC).toLocalDate();
        }
    }

    @Scheduled(fixedDelay = 300_000)
    @Transactional
    public int recomputeAllCustomerAccounts() {
        List<UUID> customerAccountIds = jdbcTemplate.queryForList(
                "SELECT id FROM accounts WHERE account_category = 'CUSTOMER' AND status = 'ACTIVE'",
                UUID.class
        );
        for (UUID id : customerAccountIds) {
            recomputeForAccount(id);
        }
        return customerAccountIds.size();
    }

    @Transactional
    public AccountAnalyticsResponse refreshForUserAccount(UUID userId, UUID accountId) {
        requireOwnedCustomerAccount(userId, accountId);
        recomputeForAccount(accountId);
        return getAccountAnalytics(userId, accountId);
    }

    @Transactional
    public void recomputeForAccount(UUID accountId) {
        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));

        List<LedgerTxRow> rows = fetch90DayRows(accountId);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);

        // 1. Recurring Bill Detection
        List<RecurringBill> bills = detectRecurringBills(accountId, rows, today);
        recurringBillRepository.deleteByAccountId(accountId);
        recurringBillRepository.flush();
        if (!bills.isEmpty()) {
            recurringBillRepository.saveAll(bills);
        }

        // 2. Modified Z-Score Spend Anomaly Detection
        List<SpendAnomaly> anomalies = detectSpendAnomalies(accountId, rows);
        spendAnomalyRepository.deleteByAccountId(accountId);
        spendAnomalyRepository.flush();
        if (!anomalies.isEmpty()) {
            spendAnomalyRepository.saveAll(anomalies);
        }

        // 3. 30-Day p10/p50/p90 Balance Forecast
        List<CashflowForecast> forecasts = compute30DayForecast(account, rows, bills, today);
        forecastRepository.deleteByAccountId(accountId);
        forecastRepository.flush();
        forecastRepository.saveAll(forecasts);

        evictCache(accountId);
    }

    @Transactional
    public AccountAnalyticsResponse getAccountAnalytics(UUID userId, UUID accountId) {
        AccountMeta meta = requireOwnedCustomerAccount(userId, accountId);

        try {
            String cached = redisTemplate.opsForValue().get(CACHE_PREFIX + accountId);
            if (cached != null) {
                return jsonMapper.readValue(cached, AccountAnalyticsResponse.class);
            }
        } catch (RuntimeException ignored) {
            // Fall through to DB
        }

        List<CashflowForecast> forecasts = forecastRepository.findByAccountIdOrderByForecastDateAsc(accountId);
        if (forecasts.isEmpty()) {
            recomputeForAccount(accountId);
            forecasts = forecastRepository.findByAccountIdOrderByForecastDateAsc(accountId);
        }

        Account account = accountRepository.findById(accountId).orElseThrow();
        List<LedgerTxRow> rows = fetch90DayRows(accountId);
        LocalDate today = LocalDate.now(ZoneOffset.UTC);
        List<HistoricalBalancePoint> historical = buildHistoricalDailySeries(
                account.getPostedBalanceMinor(),
                rows,
                today
        );

        List<ForecastPoint> forecastSeries = forecasts.stream()
                .map(f -> new ForecastPoint(
                        f.getForecastDate(),
                        f.getProjectedBalanceMinor(),
                        f.getLowerBoundMinor(),
                        f.getUpperBoundMinor()
                ))
                .toList();

        List<RecurringBillDto> billDtos = recurringBillRepository.findByAccountIdOrderByNextDueDateAsc(accountId)
                .stream()
                .map(b -> new RecurringBillDto(
                        b.getId(),
                        b.getMerchantLabel(),
                        b.getCategory(),
                        b.getExpectedAmountMinor(),
                        b.getIntervalDays(),
                        b.getNextDueDate(),
                        b.getConfidence()
                ))
                .toList();

        List<SpendAnomalyDto> anomalyDtos = spendAnomalyRepository.findByAccountIdOrderByOccurredAtDesc(accountId)
                .stream()
                .map(a -> new SpendAnomalyDto(
                        a.getId(),
                        a.getLedgerLineId(),
                        a.getCategory(),
                        a.getAmountMinor(),
                        a.getBaselineMedianMinor(),
                        a.getModifiedZScore(),
                        a.getSeverity(),
                        a.getExplanation(),
                        a.getOccurredAt()
                ))
                .toList();

        Instant computedAt = forecasts.isEmpty() ? Instant.now() : forecasts.getFirst().getComputedAt();
        AccountAnalyticsResponse response = new AccountAnalyticsResponse(
                accountId,
                meta.getAccountNumber(),
                meta.getCurrency(),
                computedAt,
                historical,
                forecastSeries,
                billDtos,
                anomalyDtos
        );

        try {
            redisTemplate.opsForValue().set(
                    CACHE_PREFIX + accountId,
                    jsonMapper.writeValueAsString(response),
                    60,
                    TimeUnit.SECONDS
            );
        } catch (RuntimeException ignored) {
            // Best-effort cache write
        }

        return response;
    }

    @Transactional(readOnly = true)
    public MonthlyStatementResponse getMonthlyStatement(UUID userId, UUID accountId, int year, int month) {
        AccountMeta meta = requireOwnedCustomerAccount(userId, accountId);
        if (month < 1 || month > 12 || year < 2000 || year > 2100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid statement year/month");
        }
        YearMonth ym = YearMonth.of(year, month);
        Instant start = ym.atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();
        Instant end = ym.plusMonths(1).atDay(1).atStartOfDay(ZoneOffset.UTC).toInstant();

        Long opening = jdbcTemplate.queryForObject(
                """
                SELECT COALESCE(SUM(
                    CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE -amount_minor END
                ), 0)
                FROM ledger_lines
                WHERE account_id = ? AND created_at < ?
                """,
                Long.class,
                accountId,
                Timestamp.from(start)
        );
        long openingBalance = opening != null ? opening : 0L;

        List<StatementLineDto> lines = jdbcTemplate.query(
                """
                SELECT l.id, l.journal_entry_id, j.reference_type, j.description,
                       l.direction, l.amount_minor, l.balance_after_minor, l.created_at
                FROM ledger_lines l
                JOIN journal_entries j ON j.id = l.journal_entry_id
                WHERE l.account_id = ?
                  AND l.created_at >= ?
                  AND l.created_at < ?
                ORDER BY l.created_at ASC, l.id ASC
                """,
                (rs, rowNum) -> new StatementLineDto(
                        UUID.fromString(rs.getString("id")),
                        UUID.fromString(rs.getString("journal_entry_id")),
                        rs.getString("reference_type"),
                        rs.getString("description"),
                        LedgerDirection.valueOf(rs.getString("direction")),
                        rs.getLong("amount_minor"),
                        rs.getLong("balance_after_minor"),
                        rs.getTimestamp("created_at").toInstant()
                ),
                accountId,
                Timestamp.from(start),
                Timestamp.from(end)
        );

        long totalCredits = 0L;
        long totalDebits = 0L;
        for (StatementLineDto line : lines) {
            if (line.direction() == LedgerDirection.CREDIT) {
                totalCredits = Math.addExact(totalCredits, line.amountMinor());
            } else {
                totalDebits = Math.addExact(totalDebits, line.amountMinor());
            }
        }
        long closingBalance = openingBalance + totalCredits - totalDebits;

        return new MonthlyStatementResponse(
                accountId,
                meta.getAccountNumber(),
                meta.getCurrency(),
                year,
                month,
                openingBalance,
                closingBalance,
                totalCredits,
                totalDebits,
                lines
        );
    }

    @Transactional(readOnly = true)
    public SettlementDrawerResponse getJournalLegsForAccount(UUID userId, UUID accountId, UUID journalEntryId) {
        requireOwnedCustomerAccount(userId, accountId);
        JournalEntry entry = journalEntryRepository.findById(journalEntryId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Journal entry not found"));

        List<LedgerLine> lines = ledgerLineRepository.findByJournalEntryIdOrderByCreatedAtAsc(journalEntryId);
        boolean touchesAccount = lines.stream().anyMatch(l -> l.getAccountId().equals(accountId));
        if (!touchesAccount) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Journal entry does not belong to account");
        }

        List<SettlementLegDto> legs = lines.stream()
                .map(line -> {
                    AccountMeta legMeta = accountRepository.findMetaById(line.getAccountId()).orElse(null);
                    return new SettlementLegDto(
                            line.getId(),
                            legMeta != null ? legMeta.getAccountNumber() : line.getAccountId().toString(),
                            legMeta != null ? legMeta.getAccountCategory() : null,
                            line.getDirection(),
                            line.getAmountMinor(),
                            line.getCurrency(),
                            line.getBalanceAfterMinor()
                    );
                })
                .toList();

        return new SettlementDrawerResponse(
                entry.getId(),
                entry.getReferenceType(),
                entry.getReferenceId(),
                entry.getDescription(),
                entry.getReversesEntryId(),
                entry.getCreatedAt(),
                legs
        );
    }

    private List<LedgerTxRow> fetch90DayRows(UUID accountId) {
        Instant cutoff = Instant.now().minus(90, ChronoUnit.DAYS);
        return jdbcTemplate.query(
                """
                SELECT l.id AS line_id,
                       l.direction AS direction,
                       l.amount_minor AS amount_minor,
                       l.created_at AS occurred_at,
                       j.reference_type AS reference_type,
                       j.description AS description,
                       COALESCE(t.category, j.reference_type) AS category,
                       t.recipient_account_id AS recipient_account_id
                FROM ledger_lines l
                JOIN journal_entries j ON j.id = l.journal_entry_id
                LEFT JOIN transfers t ON t.id = j.reference_id AND j.reference_type = 'TRANSFER'
                WHERE l.account_id = ?
                  AND l.created_at >= ?
                ORDER BY l.created_at ASC, l.id ASC
                """,
                (rs, rowNum) -> {
                    String rawRecipient = rs.getString("recipient_account_id");
                    return new LedgerTxRow(
                            UUID.fromString(rs.getString("line_id")),
                            LedgerDirection.valueOf(rs.getString("direction")),
                            rs.getLong("amount_minor"),
                            rs.getTimestamp("occurred_at").toInstant(),
                            rs.getString("reference_type"),
                            rs.getString("description"),
                            rs.getString("category"),
                            rawRecipient != null ? UUID.fromString(rawRecipient) : null
                    );
                },
                accountId,
                Timestamp.from(cutoff)
        );
    }

    private List<RecurringBill> detectRecurringBills(UUID accountId, List<LedgerTxRow> rows, LocalDate today) {
        Map<String, List<LedgerTxRow>> clusters = new LinkedHashMap<>();
        for (LedgerTxRow row : rows) {
            if (row.direction() != LedgerDirection.DEBIT) {
                continue;
            }
            if (!"TRANSFER".equals(row.referenceType()) && !"WITHDRAWAL".equals(row.referenceType())) {
                continue;
            }
            String key = row.recipientAccountId() != null
                    ? "TO:" + row.recipientAccountId() + "|" + row.category()
                    : "DESC:" + row.description().trim().toLowerCase(Locale.ROOT) + "|" + row.category();
            clusters.computeIfAbsent(key, ignored -> new ArrayList<>()).add(row);
        }

        List<RecurringBill> detected = new ArrayList<>();
        for (List<LedgerTxRow> cluster : clusters.values()) {
            if (cluster.size() < 2) {
                continue;
            }
            cluster.sort(Comparator.comparing(LedgerTxRow::occurredAt));

            List<Double> intervals = new ArrayList<>();
            for (int i = 1; i < cluster.size(); i++) {
                long days = ChronoUnit.DAYS.between(cluster.get(i - 1).dateUtc(), cluster.get(i).dateUtc());
                if (days >= 1) {
                    intervals.add((double) days);
                }
            }
            if (intervals.isEmpty()) {
                continue;
            }

            double meanInterval = intervals.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
            double stdInterval = stdDev(intervals, meanInterval);

            List<Double> amounts = cluster.stream().map(r -> (double) r.amountMinor()).toList();
            double meanAmount = amounts.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
            double stdAmount = stdDev(amounts, meanAmount);
            double cvAmount = meanAmount > 0 ? stdAmount / meanAmount : 1.0;

            if (meanInterval >= 5.0 && meanInterval <= 35.0 && stdInterval <= 5.0 && cvAmount <= 0.18) {
                int intervalDays = Math.max(1, (int) Math.round(meanInterval));
                LocalDate nextDue = cluster.getLast().dateUtc().plusDays(intervalDays);
                while (nextDue.isBefore(today)) {
                    nextDue = nextDue.plusDays(intervalDays);
                }
                double confidence = Math.clamp(1.0 - (stdInterval / 10.0) - (cvAmount * 1.5), 0.50, 0.99);
                LedgerTxRow latest = cluster.getLast();
                detected.add(new RecurringBill(
                        UUID.randomUUID(),
                        accountId,
                        latest.description(),
                        latest.category(),
                        Math.round(meanAmount),
                        intervalDays,
                        nextDue,
                        Math.round(confidence * 100.0) / 100.0
                ));
            }
        }
        return detected;
    }

    private List<SpendAnomaly> detectSpendAnomalies(UUID accountId, List<LedgerTxRow> rows) {
        Map<String, List<LedgerTxRow>> byCategory = new LinkedHashMap<>();
        for (LedgerTxRow row : rows) {
            if (row.direction() == LedgerDirection.DEBIT) {
                byCategory.computeIfAbsent(row.category(), ignored -> new ArrayList<>()).add(row);
            }
        }

        List<SpendAnomaly> anomalies = new ArrayList<>();
        for (Map.Entry<String, List<LedgerTxRow>> entry : byCategory.entrySet()) {
            List<LedgerTxRow> catRows = entry.getValue();
            if (catRows.size() < 3) {
                continue;
            }
            double[] amounts = catRows.stream().mapToDouble(r -> r.amountMinor()).sorted().toArray();
            double median = median(amounts);
            double[] absDevs = Arrays.stream(amounts).map(a -> Math.abs(a - median)).sorted().toArray();
            double rawMad = median(absDevs);
            // Iglewicz-Hoaglin Modified Z-score scale factor (rawMad / 0.6745)
            double scale = rawMad > 0.0 ? rawMad / 0.6745 : Math.max(median * 0.15, 500.0);

            for (LedgerTxRow row : catRows) {
                double z = (row.amountMinor() - median) / scale;
                if (z >= 3.5) {
                    AnomalySeverity severity = z >= 5.0 ? AnomalySeverity.HIGH : AnomalySeverity.MODERATE;
                    double ratio = row.amountMinor() / Math.max(median, 100.0);
                    String explanation = String.format(
                            Locale.US,
                            "%.1fx above your 90-day %s baseline ($%.2f)",
                            ratio,
                            entry.getKey(),
                            median / 100.0
                    );
                    anomalies.add(new SpendAnomaly(
                            UUID.randomUUID(),
                            accountId,
                            row.lineId(),
                            entry.getKey(),
                            row.amountMinor(),
                            Math.round(median),
                            Math.round(z * 100.0) / 100.0,
                            severity,
                            explanation,
                            row.occurredAt()
                    ));
                }
            }
        }
        anomalies.sort(Comparator.comparing(SpendAnomaly::getOccurredAt).reversed());
        return anomalies;
    }

    private List<CashflowForecast> compute30DayForecast(
            Account account,
            List<LedgerTxRow> rows,
            List<RecurringBill> bills,
            LocalDate today
    ) {
        List<HistoricalBalancePoint> history = buildHistoricalDailySeries(
                account.getPostedBalanceMinor(),
                rows,
                today
        );

        // Compute daily net cash flows over the past 60 days for exponential smoothing
        Map<LocalDate, Long> dailyNets = new HashMap<>();
        for (LedgerTxRow row : rows) {
            long signed = row.direction().signedAmount(row.amountMinor());
            dailyNets.merge(row.dateUtc(), signed, Math::addExact);
        }

        double smoothedNet = 0.0;
        double alpha = 0.25;
        List<Double> netSeries = new ArrayList<>(HISTORY_DAYS);
        for (int i = HISTORY_DAYS - 1; i >= 0; i--) {
            LocalDate d = today.minusDays(i);
            double net = dailyNets.getOrDefault(d, 0L);
            netSeries.add(net);
            smoothedNet = (i == HISTORY_DAYS - 1) ? net : alpha * net + (1.0 - alpha) * smoothedNet;
        }

        double meanNet = netSeries.stream().mapToDouble(Double::doubleValue).average().orElse(0.0);
        double dailySigma = Math.max(stdDev(netSeries, meanNet), 1500.0);
        // Cap extreme drift on brand-new accounts funded with a single large deposit
        double discretionaryDrift = Math.clamp(smoothedNet * 0.35, -25_000.0, 25_000.0);

        Map<LocalDate, Long> scheduledBillOutflows = new HashMap<>();
        LocalDate horizonEnd = today.plusDays(FORECAST_DAYS);
        for (RecurringBill bill : bills) {
            LocalDate due = bill.getNextDueDate();
            while (!due.isAfter(horizonEnd)) {
                if (due.isAfter(today)) {
                    scheduledBillOutflows.merge(due, bill.getExpectedAmountMinor(), Math::addExact);
                }
                due = due.plusDays(bill.getIntervalDays());
            }
        }

        double runningP50 = account.getPostedBalanceMinor();
        List<CashflowForecast> forecasts = new ArrayList<>(FORECAST_DAYS);
        for (int day = 1; day <= FORECAST_DAYS; day++) {
            LocalDate date = today.plusDays(day);
            long billOut = scheduledBillOutflows.getOrDefault(date, 0L);
            runningP50 = runningP50 + discretionaryDrift - billOut;
            double spread = 1.2816 * dailySigma * Math.sqrt(day);
            forecasts.add(new CashflowForecast(
                    UUID.randomUUID(),
                    account.getId(),
                    date,
                    Math.round(runningP50),
                    Math.round(runningP50 - spread),
                    Math.round(runningP50 + spread)
            ));
        }
        return forecasts;
    }

    private List<HistoricalBalancePoint> buildHistoricalDailySeries(
            long currentPostedBalanceMinor,
            List<LedgerTxRow> rows,
            LocalDate today
    ) {
        Map<LocalDate, Long> dailyNets = new HashMap<>();
        for (LedgerTxRow row : rows) {
            long signed = row.direction().signedAmount(row.amountMinor());
            dailyNets.merge(row.dateUtc(), signed, Math::addExact);
        }

        long[] balances = new long[HISTORY_DAYS];
        long cursorBalance = currentPostedBalanceMinor;
        for (int idx = HISTORY_DAYS - 1; idx >= 0; idx--) {
            balances[idx] = cursorBalance;
            LocalDate date = today.minusDays(HISTORY_DAYS - 1 - idx);
            long dayNet = dailyNets.getOrDefault(date, 0L);
            cursorBalance -= dayNet;
        }

        List<HistoricalBalancePoint> series = new ArrayList<>(HISTORY_DAYS);
        for (int idx = 0; idx < HISTORY_DAYS; idx++) {
            LocalDate date = today.minusDays(HISTORY_DAYS - 1 - idx);
            series.add(new HistoricalBalancePoint(date, balances[idx]));
        }
        return series;
    }

    private AccountMeta requireOwnedCustomerAccount(UUID userId, UUID accountId) {
        AccountMeta meta = accountRepository.findMetaById(accountId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Account not found"));
        if (meta.getAccountCategory() != AccountCategory.CUSTOMER || !userId.equals(meta.getOwnerUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Access denied to account");
        }
        return meta;
    }

    private void evictCache(UUID accountId) {
        try {
            redisTemplate.delete(CACHE_PREFIX + accountId);
        } catch (RuntimeException ignored) {
            // Non-fatal
        }
    }

    private static double median(double[] sortedValues) {
        int n = sortedValues.length;
        if (n == 0) {
            return 0.0;
        }
        if (n % 2 == 1) {
            return sortedValues[n / 2];
        }
        return (sortedValues[n / 2 - 1] + sortedValues[n / 2]) / 2.0;
    }

    private static double stdDev(List<Double> values, double mean) {
        if (values.size() < 2) {
            return 0.0;
        }
        double sumSq = 0.0;
        for (double v : values) {
            double diff = v - mean;
            sumSq += diff * diff;
        }
        return Math.sqrt(sumSq / values.size());
    }
}
