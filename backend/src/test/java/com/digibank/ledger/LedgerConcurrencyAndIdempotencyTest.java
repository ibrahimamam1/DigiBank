package com.digibank.ledger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.digibank.accounts.web.AccountDtos.CashMovementRequest;
import com.digibank.accounts.web.AccountDtos.OpenAccountRequest;
import com.digibank.accounts.service.AccountService;
import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.repository.UserRepository;
import com.digibank.identity.security.JwtService;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountHold;
import com.digibank.ledger.domain.AccountType;
import com.digibank.ledger.domain.JournalEntry;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.ledger.service.InsufficientFundsException;
import com.digibank.ledger.service.LedgerPostingService;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class LedgerConcurrencyAndIdempotencyTest {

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
        registry.add("spring.datasource.hikari.maximum-pool-size", () -> "20");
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
    private AccountService accountService;

    @Autowired
    private LedgerPostingService ledgerPostingService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JsonMapper jsonMapper;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(correlationIdFilter)
                .apply(springSecurity())
                .build();
    }

    @Test
    void doubleSpendRaceAllowsExactlyOneWithdrawalOutOf50ConcurrentThreads() throws Exception {
        User user = createCustomer("race@digibank.test");
        UUID accountId = accountService.openCustomerAccount(
                user.getId(),
                new OpenAccountRequest(AccountType.CHECKING, "USD"),
                "127.0.0.1"
        ).id();

        accountService.deposit(
                user.getId(),
                "CUSTOMER",
                new CashMovementRequest(accountId, 50_000L, "USD", "Initial funding"),
                "127.0.0.1"
        );

        int threads = 50;
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch startGate = new CountDownLatch(1);
        AtomicInteger successes = new AtomicInteger();
        AtomicInteger insufficientFailures = new AtomicInteger();
        List<Future<Void>> futures = new ArrayList<>();

        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit((Callable<Void>) () -> {
                startGate.await();
                try {
                    accountService.withdraw(
                            user.getId(),
                            "CUSTOMER",
                            new CashMovementRequest(accountId, 50_000L, "USD", "Race withdraw"),
                            "127.0.0.1"
                    );
                    successes.incrementAndGet();
                } catch (InsufficientFundsException ex) {
                    insufficientFailures.incrementAndGet();
                }
                return null;
            }));
        }

        startGate.countDown();
        for (Future<Void> future : futures) {
            future.get();
        }
        pool.close();

        assertThat(successes.get()).isEqualTo(1);
        assertThat(insufficientFailures.get()).isEqualTo(49);

        Account finalAccount = accountRepository.findById(accountId).orElseThrow();
        assertThat(finalAccount.getPostedBalanceMinor()).isZero();
        assertThat(finalAccount.getAvailableBalanceMinor()).isZero();
        assertSystemZeroSumInvariant();
    }

    @Test
    void crossAccountDeadlockTestCompletes100OppositeTransfersWithZeroDeadlocks() throws Exception {
        User alice = createCustomer("alice-dl@digibank.test");
        User bob = createCustomer("bob-dl@digibank.test");

        UUID accountA = accountService.openCustomerAccount(
                alice.getId(),
                new OpenAccountRequest(AccountType.CHECKING, "USD"),
                "127.0.0.1"
        ).id();
        UUID accountB = accountService.openCustomerAccount(
                bob.getId(),
                new OpenAccountRequest(AccountType.CHECKING, "USD"),
                "127.0.0.1"
        ).id();

        accountService.deposit(
                alice.getId(),
                "CUSTOMER",
                new CashMovementRequest(accountA, 1_000_000L, "USD", "Seed A"),
                "127.0.0.1"
        );
        accountService.deposit(
                bob.getId(),
                "CUSTOMER",
                new CashMovementRequest(accountB, 1_000_000L, "USD", "Seed B"),
                "127.0.0.1"
        );

        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch startGate = new CountDownLatch(1);
        List<Future<Void>> futures = new ArrayList<>();

        for (int i = 0; i < 50; i++) {
            final int idx = i;
            futures.add(pool.submit((Callable<Void>) () -> {
                startGate.await();
                ledgerPostingService.transferBetweenAccounts(
                        accountA,
                        accountB,
                        1_000L,
                        "USD",
                        UUID.randomUUID(),
                        "TEST_TRANSFER",
                        "A->B #" + idx
                );
                return null;
            }));
            futures.add(pool.submit((Callable<Void>) () -> {
                startGate.await();
                ledgerPostingService.transferBetweenAccounts(
                        accountB,
                        accountA,
                        1_000L,
                        "USD",
                        UUID.randomUUID(),
                        "TEST_TRANSFER",
                        "B->A #" + idx
                );
                return null;
            }));
        }

        startGate.countDown();
        for (Future<Void> future : futures) {
            future.get();
        }
        pool.close();

        Account finalA = accountRepository.findById(accountA).orElseThrow();
        Account finalB = accountRepository.findById(accountB).orElseThrow();
        assertThat(finalA.getPostedBalanceMinor()).isEqualTo(1_000_000L);
        assertThat(finalB.getPostedBalanceMinor()).isEqualTo(1_000_000L);
        assertSystemZeroSumInvariant();
    }

    @Test
    void idempotencyEnforcesReplay409InProgressAnd422PayloadMismatch() throws Exception {
        User user = createCustomer("idem@digibank.test");
        String token = jwtService.issueAccessToken(user);
        UUID accountId = accountService.openCustomerAccount(
                user.getId(),
                new OpenAccountRequest(AccountType.CHECKING, "USD"),
                "127.0.0.1"
        ).id();

        String idemKey = UUID.randomUUID().toString();
        String payload = """
                {"accountId":"%s","amountMinor":10000,"currency":"USD","description":"Idempotent deposit"}
                """.formatted(accountId);

        MvcResult first = mockMvc.perform(post("/api/v1/deposits")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "false"))
                .andExpect(jsonPath("$.postedBalanceMinor").value(10_000))
                .andReturn();

        // Identical replay returns exact cached response without moving funds again
        MvcResult replay = mockMvc.perform(post("/api/v1/deposits")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.postedBalanceMinor").value(10_000))
                .andReturn();

        assertThat(replay.getResponse().getContentAsString())
                .isEqualTo(first.getResponse().getContentAsString());

        // Different payload under same Idempotency-Key -> 422
        String mutatedPayload = """
                {"accountId":"%s","amountMinor":25000,"currency":"USD","description":"Idempotent deposit"}
                """.formatted(accountId);
        mockMvc.perform(post("/api/v1/deposits")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mutatedPayload))
                .andExpect(status().isUnprocessableContent());

        // Simulated IN_PROGRESS key from concurrent thread -> 409 Conflict
        String inFlightKey = UUID.randomUUID().toString();
        String inFlightPayload = """
                {"accountId":"%s","amountMinor":5000,"currency":"USD","description":"Concurrent"}
                """.formatted(accountId);
        String canonicalHash = JwtService.sha256Hex(
                jsonMapper.writeValueAsString(new CashMovementRequest(accountId, 5000L, "USD", "Concurrent"))
        );
        jdbcTemplate.update(
                """
                INSERT INTO idempotency_keys (
                    id, user_id, endpoint, idempotency_key, request_hash, status, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, 'IN_PROGRESS', NOW(), NOW())
                """,
                UUID.randomUUID(),
                user.getId(),
                "POST:/api/v1/deposits",
                inFlightKey,
                canonicalHash
        );
        mockMvc.perform(post("/api/v1/deposits")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", inFlightKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(inFlightPayload))
                .andExpect(status().isConflict());

        assertThat(accountRepository.findById(accountId).orElseThrow().getPostedBalanceMinor())
                .isEqualTo(10_000L);
    }

    @Test
    void holdsReversalsCardOptimisticLockAndLedgerImmutabilityWorkEndToEnd() throws Exception {
        User alice = createCustomer("hold-alice@digibank.test");
        User bob = createCustomer("hold-bob@digibank.test");
        String aliceToken = jwtService.issueAccessToken(alice);

        UUID accountA = accountService.openCustomerAccount(
                alice.getId(),
                new OpenAccountRequest(AccountType.CHECKING, "USD"),
                "127.0.0.1"
        ).id();
        UUID accountB = accountService.openCustomerAccount(
                bob.getId(),
                new OpenAccountRequest(AccountType.CHECKING, "USD"),
                "127.0.0.1"
        ).id();

        accountService.deposit(
                alice.getId(),
                "CUSTOMER",
                new CashMovementRequest(accountA, 80_000L, "USD", "Payroll"),
                "127.0.0.1"
        );

        // Place hold -> available drops, posted unchanged
        AccountHold hold = ledgerPostingService.placeHold(
                accountA,
                UUID.randomUUID(),
                30_000L,
                "USD",
                "STEP_UP_MFA",
                Instant.now().plusSeconds(300)
        );
        Account afterHold = accountRepository.findById(accountA).orElseThrow();
        assertThat(afterHold.getPostedBalanceMinor()).isEqualTo(80_000L);
        assertThat(afterHold.getPendingHoldsMinor()).isEqualTo(30_000L);
        assertThat(afterHold.getAvailableBalanceMinor()).isEqualTo(50_000L);

        // Capture hold -> debits A, credits B
        JournalEntry capturedEntry = ledgerPostingService.captureHoldAndPost(
                hold.getId(),
                accountB,
                "TRANSFER",
                hold.getTransferId(),
                "Captured transfer"
        );
        Account afterCaptureA = accountRepository.findById(accountA).orElseThrow();
        Account afterCaptureB = accountRepository.findById(accountB).orElseThrow();
        assertThat(afterCaptureA.getPostedBalanceMinor()).isEqualTo(50_000L);
        assertThat(afterCaptureA.getPendingHoldsMinor()).isZero();
        assertThat(afterCaptureB.getPostedBalanceMinor()).isEqualTo(30_000L);

        // Compensating reversal restores balances without mutating original lines
        JournalEntry reversal = ledgerPostingService.reverseJournalEntry(
                capturedEntry.getId(),
                UUID.randomUUID(),
                "Confirmed fraud reversal"
        );
        assertThat(reversal.getReversesEntryId()).isEqualTo(capturedEntry.getId());
        assertThat(accountRepository.findById(accountA).orElseThrow().getPostedBalanceMinor()).isEqualTo(80_000L);
        assertThat(accountRepository.findById(accountB).orElseThrow().getPostedBalanceMinor()).isZero();

        // Ledger cursor pagination endpoint
        mockMvc.perform(get("/api/v1/accounts/" + accountA + "/ledger?limit=2")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").isNotEmpty());

        // Virtual card issuance + optimistic locking conflict test
        MvcResult cardRes = mockMvc.perform(post("/api/v1/cards")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountId\":\"" + accountA + "\",\"dailyLimitMinor\":200000}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.version").value(0))
                .andReturn();
        JsonNode cardJson = jsonMapper.readTree(cardRes.getResponse().getContentAsString());
        String cardId = cardJson.get("id").asString();

        mockMvc.perform(patch("/api/v1/cards/" + cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"status":"FROZEN","dailyLimitMinor":150000,"onlineEnabled":false,"internationalEnabled":false}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.status").value("FROZEN"));

        // Stale version=0 fails with 409 Conflict
        mockMvc.perform(patch("/api/v1/cards/" + cardId)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"status":"ACTIVE","dailyLimitMinor":150000,"onlineEnabled":true,"internationalEnabled":false}
                                """))
                .andExpect(status().isConflict());

        // Immutability triggers reject direct SQL UPDATE/DELETE on ledger_lines & journal_entries
        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE ledger_lines SET amount_minor = 1 WHERE journal_entry_id = ?",
                capturedEntry.getId()
        ))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM journal_entries WHERE id = ?",
                capturedEntry.getId()
        ))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        assertSystemZeroSumInvariant();
    }

    private User createCustomer(String email) {
        return userRepository.save(new User(
                UUID.randomUUID(),
                email,
                passwordEncoder.encode("StrongPass123!"),
                "Test User",
                UserRole.CUSTOMER
        ));
    }

    private void assertSystemZeroSumInvariant() {
        Long netSystemBalance = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(posted_balance_minor), 0) FROM accounts",
                Long.class
        );
        assertThat(netSystemBalance).isZero();

        Long debitCreditDiff = jdbcTemplate.queryForObject(
                """
                SELECT COALESCE(SUM(
                    CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE -amount_minor END
                ), 0)
                FROM ledger_lines
                """,
                Long.class
        );
        assertThat(debitCreditDiff).isZero();

        Integer mismatchedAccounts = jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*)
                FROM accounts a
                LEFT JOIN (
                    SELECT account_id,
                           COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE -amount_minor END), 0) AS ledger_sum
                    FROM ledger_lines
                    GROUP BY account_id
                ) l ON l.account_id = a.id
                WHERE a.posted_balance_minor <> COALESCE(l.ledger_sum, 0)
                """,
                Integer.class
        );
        assertThat(mismatchedAccounts).isZero();
    }
}
