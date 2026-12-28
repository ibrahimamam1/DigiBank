package com.digibank.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.digibank.accounts.service.AccountService;
import com.digibank.accounts.web.AccountDtos.CashMovementRequest;
import com.digibank.accounts.web.AccountDtos.OpenAccountRequest;
import com.digibank.analytics.service.AnalyticsEngineService;
import com.digibank.analytics.web.AnalyticsDtos.AccountAnalyticsResponse;
import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.repository.UserRepository;
import com.digibank.identity.security.JwtService;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountType;
import com.digibank.ledger.domain.JournalEntry;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.service.LedgerPostingService;
import com.digibank.risk.domain.RiskBand;
import com.digibank.transfers.domain.Transfer;
import com.digibank.transfers.domain.TransferStatus;
import com.digibank.transfers.repository.TransferRepository;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpHeaders;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class AnalyticsAndStatementsIntegrationTest {

    @Container
    static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(
            DockerImageName.parse("postgres:18-alpine")
    );

    @Container
    static final GenericContainer<?> REDIS = new GenericContainer<>(DockerImageName.parse("redis:8-alpine"))
            .withExposedPorts(6379);

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("spring.data.redis.url",
                () -> "redis://" + REDIS.getHost() + ":" + REDIS.getMappedPort(6379));
        registry.add("spring.task.scheduling.enabled", () -> "false");
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private CorrelationIdFilter correlationIdFilter;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TransferRepository transferRepository;

    @Autowired
    private AccountService accountService;

    @Autowired
    private LedgerPostingService ledgerPostingService;

    @Autowired
    private AnalyticsEngineService analyticsService;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(correlationIdFilter)
                .apply(springSecurity())
                .build();
    }

    @Test
    void detectsRecurringBillsAnomaliesForecastsAndServesCachedAnalyticsAndStatements() throws Exception {
        User customer = createUser("analytics-cust@digibank.test");
        User landlord = createUser("analytics-landlord@digibank.test");
        User restaurant = createUser("analytics-dining@digibank.test");
        String token = jwtService.issueAccessToken(customer);

        Account src = openAndFund(customer, 1_000_000L);
        Account landlordAcct = openAndFund(landlord, 10_000L);
        Account diningAcct = openAndFund(restaurant, 10_000L);

        // Seed 3 monthly recurring rent payments (days -65, -35, -5)
        seedHistoricalTransfer(customer.getId(), src.getId(), landlordAcct.getId(),
                120_000L, "RENT", "Oakwood Apartments Rent", Instant.now().minus(65, ChronoUnit.DAYS));
        seedHistoricalTransfer(customer.getId(), src.getId(), landlordAcct.getId(),
                120_000L, "RENT", "Oakwood Apartments Rent", Instant.now().minus(35, ChronoUnit.DAYS));
        seedHistoricalTransfer(customer.getId(), src.getId(), landlordAcct.getId(),
                120_000L, "RENT", "Oakwood Apartments Rent", Instant.now().minus(5, ChronoUnit.DAYS));

        // Seed 6 baseline DINING transactions (~22,000-29,000 XAF) + 1 large outlier (480,000 XAF)
        long[] baselineMeals = {2_200L, 2_450L, 2_600L, 2_500L, 2_800L, 2_350L};
        for (int i = 0; i < baselineMeals.length; i++) {
            seedHistoricalTransfer(customer.getId(), src.getId(), diningAcct.getId(),
                    baselineMeals[i], "DINING", "Bistro Lunch #" + i,
                    Instant.now().minus(40L - i * 5L, ChronoUnit.DAYS));
        }
        UUID outlierJournalId = seedHistoricalTransfer(customer.getId(), src.getId(), diningAcct.getId(),
                48_000L, "DINING", "VIP Gala Dinner", Instant.now().minus(1, ChronoUnit.DAYS));

        // Trigger batch analytics computation
        AccountAnalyticsResponse analytics = analyticsService.refreshForUserAccount(customer.getId(), src.getId());

        assertThat(analytics.historicalSeries()).hasSize(60);
        assertThat(analytics.forecastSeries()).hasSize(30);
        assertThat(analytics.forecastSeries()).allSatisfy(pt -> {
            assertThat(pt.lowerBoundMinor()).isLessThanOrEqualTo(pt.projectedBalanceMinor());
            assertThat(pt.projectedBalanceMinor()).isLessThanOrEqualTo(pt.upperBoundMinor());
        });

        assertThat(analytics.recurringBills())
                .anySatisfy(bill -> {
                    assertThat(bill.category()).isEqualTo("RENT");
                    assertThat(bill.intervalDays()).isBetween(28, 32);
                    assertThat(bill.expectedAmountMinor()).isEqualTo(120_000L);
                });

        assertThat(analytics.anomalies()).hasSize(1);
        assertThat(analytics.anomalies().getFirst().category()).isEqualTo("DINING");
        assertThat(analytics.anomalies().getFirst().modifiedZScore()).isGreaterThanOrEqualTo(5.0);
        assertThat(analytics.anomalies().getFirst().explanation()).contains("baseline");

        // Verify Redis cache populated and endpoint serves fast read
        assertThat(redisTemplate.hasKey("analytics:acct:" + src.getId())).isTrue();

        mockMvc.perform(get("/api/v1/analytics/accounts/" + src.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.historicalSeries.length()").value(60))
                .andExpect(jsonPath("$.forecastSeries.length()").value(30))
                .andExpect(jsonPath("$.recurringBills.length()").value(1))
                .andExpect(jsonPath("$.anomalies.length()").value(1));

        // Verify refresh endpoint recomputes cleanly
        mockMvc.perform(post("/api/v1/analytics/accounts/" + src.getId() + "/refresh")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.forecastSeries.length()").value(30));

        // Verify Monthly Statement endpoint for current month
        LocalDate now = LocalDate.now(ZoneOffset.UTC);
        mockMvc.perform(get("/api/v1/accounts/" + src.getId() + "/statement?year="
                        + now.getYear() + "&month=" + now.getMonthValue())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountNumber").value(src.getAccountNumber()))
                .andExpect(jsonPath("$.totalCreditsMinor").value(1_000_000L));

        // Verify Expandable Settlement Drawer endpoint returns balanced DEBIT + CREDIT legs
        mockMvc.perform(get("/api/v1/accounts/" + src.getId() + "/ledger/" + outlierJournalId + "/legs")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.journalEntryId").value(outlierJournalId.toString()))
                .andExpect(jsonPath("$.legs.length()").value(2));
    }

    private UUID seedHistoricalTransfer(
            UUID userId,
            UUID srcId,
            UUID dstId,
            long amountMinor,
            String category,
            String description,
            Instant occurredAt
    ) {
        UUID transferId = UUID.randomUUID();
        JournalEntry entry = ledgerPostingService.transferBetweenAccounts(
                srcId,
                dstId,
                amountMinor,
                "XAF",
                transferId,
                "TRANSFER",
                description
        );
        transferRepository.save(new Transfer(
                transferId,
                userId,
                srcId,
                dstId,
                amountMinor,
                "XAF",
                category,
                description,
                TransferStatus.POSTED,
                RiskBand.LOW,
                0.02,
                entry.getId(),
                null,
                null,
                "corr-seed"
        ));
        // Disable immutability trigger briefly only inside test helper to backdate historical timestamps
        jdbcTemplate.execute("ALTER TABLE ledger_lines DISABLE TRIGGER trg_ledger_lines_immutable");
        jdbcTemplate.update(
                "UPDATE ledger_lines SET created_at = ? WHERE journal_entry_id = ?",
                Timestamp.from(occurredAt),
                entry.getId()
        );
        jdbcTemplate.execute("ALTER TABLE ledger_lines ENABLE TRIGGER trg_ledger_lines_immutable");
        return entry.getId();
    }

    private User createUser(String email) {
        return userRepository.save(new User(
                UUID.randomUUID(),
                email,
                passwordEncoder.encode("StrongPass123!"),
                "Analytics Test User",
                UserRole.CUSTOMER
        ));
    }

    private Account openAndFund(User user, long amountMinor) {
        UUID accountId = accountService.openCustomerAccount(
                user.getId(),
                new OpenAccountRequest(AccountType.CHECKING, "XAF"),
                "127.0.0.1"
        ).id();
        accountService.deposit(
                user.getId(),
                "CUSTOMER",
                new CashMovementRequest(accountId, amountMinor, "XAF", "Seed"),
                "127.0.0.1"
        );
        return accountRepository.findById(accountId).orElseThrow();
    }
}
