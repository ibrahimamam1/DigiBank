package com.digibank.transfers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.digibank.accounts.service.AccountService;
import com.digibank.accounts.web.AccountDtos.CashMovementRequest;
import com.digibank.accounts.web.AccountDtos.OpenAccountRequest;
import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.compliance.domain.ComplianceCaseStatus;
import com.digibank.compliance.repository.ComplianceCaseRepository;
import com.digibank.events.service.OutboxRelayService;
import com.digibank.events.service.SseBrokerService;
import com.digibank.identity.domain.MfaChallengeStatus;
import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.repository.MfaChallengeRepository;
import com.digibank.identity.repository.UserRepository;
import com.digibank.identity.security.JwtService;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountType;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.risk.service.RiskScoringService;
import com.digibank.risk.service.VelocityService;
import com.digibank.transfers.domain.TransferStatus;
import com.digibank.transfers.repository.TransferRepository;
import com.digibank.transfers.service.HoldExpirationService;
import com.digibank.transfers.service.ScheduledTransferService;
import com.digibank.transfers.web.TransferDtos.CreateScheduledTransferRequest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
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
class TransferPipelineIntegrationTest {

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
        // Disable automatic background scheduling so tests assert relay/sweeper/scheduler deterministically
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
    private MfaChallengeRepository mfaChallengeRepository;

    @Autowired
    private ComplianceCaseRepository complianceCaseRepository;

    @Autowired
    private AccountService accountService;

    @Autowired
    private RiskScoringService riskScoringService;

    @Autowired
    private VelocityService velocityService;

    @Autowired
    private OutboxRelayService outboxRelayService;

    @Autowired
    private HoldExpirationService holdExpirationService;

    @Autowired
    private ScheduledTransferService scheduledTransferService;

    @Autowired
    private RedisMessageListenerContainer listenerContainer;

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
    void lowRiskTransferPostsImmediatelyAndRelaysToRedisVelocityAndPubSub() throws Exception {
        User sender = createUser("tx-low-src@digibank.test");
        User recipient = createUser("tx-low-dst@digibank.test");
        String token = jwtService.issueAccessToken(sender);

        Account src = openAndFund(sender, 500_000L);
        Account dst = openAndFund(recipient, 50_000L);
        jdbcTemplate.update("UPDATE accounts SET created_at = NOW() - INTERVAL '45 days' WHERE id = ?", src.getId());
        velocityService.recordCommittedTransfer(
                src.getId(),
                dst.getId(),
                UUID.randomUUID(),
                10_000L,
                Instant.now().minus(5, ChronoUnit.DAYS).toEpochMilli()
        );

        BlockingQueue<String> userEvents = new LinkedBlockingQueue<>();
        MessageListener listener = (msg, pattern) ->
                userEvents.add(new String(msg.getBody(), StandardCharsets.UTF_8));
        listenerContainer.addMessageListener(
                listener,
                new ChannelTopic(SseBrokerService.USER_CHANNEL_PREFIX + sender.getId())
        );

        String idemKey = UUID.randomUUID().toString();
        String payload = """
                {
                  "sourceAccountId": "%s",
                  "recipientAccountNumber": "%s",
                  "amountMinor": 7500,
                  "currency": "USD",
                  "category": "DINING",
                  "description": "Team lunch",
                  "deviceIpMismatch": false
                }
                """.formatted(src.getId(), dst.getAccountNumber());

        MvcResult res = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "false"))
                .andExpect(jsonPath("$.status").value("POSTED"))
                .andExpect(jsonPath("$.riskBand").value("LOW"))
                .andExpect(jsonPath("$.journalEntryId").isNotEmpty())
                .andReturn();

        // Idempotent replay returns exact cached response without moving money again
        mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotency-Replayed", "true"))
                .andExpect(jsonPath("$.status").value("POSTED"));

        assertThat(accountRepository.findById(src.getId()).orElseThrow().getPostedBalanceMinor()).isEqualTo(492_500L);
        assertThat(accountRepository.findById(dst.getId()).orElseThrow().getPostedBalanceMinor()).isEqualTo(57_500L);

        // Trigger relay immediately; if the 300ms @Scheduled relay already picked it up,
        // relayPendingEvents() may return 0 while the Pub/Sub and velocity updates still happen.
        outboxRelayService.relayPendingEvents();

        String publishedJson = userEvents.poll(3, TimeUnit.SECONDS);
        assertThat(publishedJson).isNotNull();
        assertThat(publishedJson).contains("TransferPosted");
        assertThat(velocityService.readVelocity(src.getId(), dst.getId(), System.currentTimeMillis()).txCount10m())
                .isEqualTo(1L);
        assertThat(res.getResponse().getContentAsString()).contains("POSTED");
        listenerContainer.removeMessageListener(listener);
    }

    @Test
    void mediumRiskMfaSupportsOtpVerificationAndLocksAfterThreeWrongAttempts() throws Exception {
        User sender = createUser("tx-mfa-src@digibank.test");
        User recipient = createUser("tx-mfa-dst@digibank.test");
        String token = jwtService.issueAccessToken(sender);

        Account src = openAndFund(sender, 1_000_000L);
        Account dst = openAndFund(recipient, 10_000L);
        jdbcTemplate.update("UPDATE accounts SET created_at = NOW() - INTERVAL '30 days' WHERE id = ?", src.getId());

        // Set broad MEDIUM band threshold temporarily to deterministically exercise MEDIUM risk across all 3 sub-flows
        riskScoringService.updateThresholds(sender.getId(), 0.000001, 0.9999);
        try {
            // 1. Happy path: verify valid OTP -> POSTED
            MvcResult mfaRes = mockMvc.perform(post("/api/v1/transfers")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "sourceAccountId": "%s",
                                      "recipientAccountId": "%s",
                                      "amountMinor": 25000,
                                      "currency": "USD",
                                      "description": "MFA happy path",
                                      "deviceIpMismatch": true
                                    }
                                    """.formatted(src.getId(), dst.getId())))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status").value("AWAITING_MFA"))
                    .andExpect(jsonPath("$.demoOtpCode").isNotEmpty())
                    .andReturn();

            JsonNode mfaJson = jsonMapper.readTree(mfaRes.getResponse().getContentAsString());
            UUID transferId = UUID.fromString(mfaJson.get("id").asString());
            String otp = mfaJson.get("demoOtpCode").asString();

            Account heldAccount = accountRepository.findById(src.getId()).orElseThrow();
            assertThat(heldAccount.getPostedBalanceMinor()).isEqualTo(1_000_000L);
            assertThat(heldAccount.getPendingHoldsMinor()).isEqualTo(25_000L);
            assertThat(heldAccount.getAvailableBalanceMinor()).isEqualTo(975_000L);

            mockMvc.perform(post("/api/v1/transfers/" + transferId + "/mfa/verify")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"otpCode\":\"" + otp + "\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value("POSTED"))
                    .andExpect(jsonPath("$.journalEntryId").isNotEmpty());

            Account settledAccount = accountRepository.findById(src.getId()).orElseThrow();
            assertThat(settledAccount.getPostedBalanceMinor()).isEqualTo(975_000L);
            assertThat(settledAccount.getPendingHoldsMinor()).isZero();
            assertThat(accountRepository.findById(dst.getId()).orElseThrow().getPostedBalanceMinor())
                    .isEqualTo(35_000L);

            // 2. Lockout path: 3 invalid OTP attempts -> LOCKED, transfer REJECTED, hold released
            MvcResult lockRes = mockMvc.perform(post("/api/v1/transfers")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "sourceAccountId": "%s",
                                      "recipientAccountId": "%s",
                                      "amountMinor": 15000,
                                      "currency": "USD",
                                      "description": "MFA lockout path",
                                      "deviceIpMismatch": true
                                    }
                                    """.formatted(src.getId(), dst.getId())))
                    .andExpect(status().isCreated())
                    .andExpect(jsonPath("$.status").value("AWAITING_MFA"))
                    .andReturn();

            JsonNode lockJson = jsonMapper.readTree(lockRes.getResponse().getContentAsString());
            UUID lockTransferId = UUID.fromString(lockJson.get("id").asString());
            UUID lockChallengeId = UUID.fromString(lockJson.get("mfaChallengeId").asString());
            String wrongOtp = "000000".equals(lockJson.get("demoOtpCode").asString()) ? "999999" : "000000";

            mockMvc.perform(post("/api/v1/transfers/" + lockTransferId + "/mfa/verify")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"otpCode\":\"" + wrongOtp + "\"}"))
                    .andExpect(status().isUnauthorized());

            mockMvc.perform(post("/api/v1/transfers/" + lockTransferId + "/mfa/verify")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"otpCode\":\"" + wrongOtp + "\"}"))
                    .andExpect(status().isUnauthorized());

            mockMvc.perform(post("/api/v1/transfers/" + lockTransferId + "/mfa/verify")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"otpCode\":\"" + wrongOtp + "\"}"))
                    .andExpect(status().isLocked());

            assertThat(mfaChallengeRepository.findById(lockChallengeId).orElseThrow().getStatus())
                    .isEqualTo(MfaChallengeStatus.LOCKED);
            assertThat(transferRepository.findById(lockTransferId).orElseThrow().getStatus())
                    .isEqualTo(TransferStatus.REJECTED);
            assertThat(accountRepository.findById(src.getId()).orElseThrow().getAvailableBalanceMinor())
                    .isEqualTo(975_000L);

            // 3. Hold expiration sweeper path
            MvcResult expRes = mockMvc.perform(post("/api/v1/transfers")
                            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                            .header("Idempotency-Key", UUID.randomUUID().toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("""
                                    {
                                      "sourceAccountId": "%s",
                                      "recipientAccountId": "%s",
                                      "amountMinor": 10000,
                                      "currency": "USD",
                                      "description": "MFA expiry path",
                                      "deviceIpMismatch": true
                                    }
                                    """.formatted(src.getId(), dst.getId())))
                    .andExpect(status().isCreated())
                    .andReturn();

            JsonNode expJson = jsonMapper.readTree(expRes.getResponse().getContentAsString());
            UUID expTransferId = UUID.fromString(expJson.get("id").asString());
            UUID expHoldId = UUID.fromString(expJson.get("holdId").asString());
            jdbcTemplate.update(
                    "UPDATE account_holds SET expires_at = NOW() - INTERVAL '10 minutes' WHERE id = ?",
                    expHoldId
            );

            int expiredCount = holdExpirationService.expireTimedOutMfaHolds();
            assertThat(expiredCount).isGreaterThanOrEqualTo(1);
            assertThat(transferRepository.findById(expTransferId).orElseThrow().getStatus())
                    .isEqualTo(TransferStatus.EXPIRED);
            assertThat(accountRepository.findById(src.getId()).orElseThrow().getPendingHoldsMinor()).isZero();
        } finally {
            riskScoringService.updateThresholds(sender.getId(), 0.35, 0.75);
        }
    }

    @Test
    void highRiskHoldCreatesComplianceCaseAndBroadcastsToComplianceChannel() throws Exception {
        User sender = createUser("tx-high-src@digibank.test");
        User recipient = createUser("tx-high-dst@digibank.test");
        String token = jwtService.issueAccessToken(sender);

        Account src = openAndFund(sender, 1_000_000L);
        Account dst = openAndFund(recipient, 5_000L);

        // Build ATO velocity burst prior to high-risk attempt
        long nowMs = System.currentTimeMillis();
        for (int i = 0; i < 4; i++) {
            velocityService.recordCommittedTransfer(
                    src.getId(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    180_000L,
                    nowMs - (i + 1L) * 60_000L
            );
        }

        BlockingQueue<String> complianceEvents = new LinkedBlockingQueue<>();
        MessageListener listener = (msg, pattern) ->
                complianceEvents.add(new String(msg.getBody(), StandardCharsets.UTF_8));
        listenerContainer.addMessageListener(listener, new ChannelTopic(SseBrokerService.COMPLIANCE_CHANNEL));

        MvcResult res = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "sourceAccountId": "%s",
                                  "recipientAccountId": "%s",
                                  "amountMinor": 880000,
                                  "currency": "USD",
                                  "description": "Suspicious burst drain",
                                  "deviceIpMismatch": true
                                }
                                """.formatted(src.getId(), dst.getId())))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("HELD_FOR_REVIEW"))
                .andExpect(jsonPath("$.riskBand").value("HIGH"))
                .andReturn();

        UUID transferId = UUID.fromString(
                jsonMapper.readTree(res.getResponse().getContentAsString()).get("id").asString()
        );
        var caze = complianceCaseRepository.findByTransferId(transferId).orElseThrow();
        assertThat(caze.getStatus()).isEqualTo(ComplianceCaseStatus.OPEN);

        outboxRelayService.relayPendingEvents();
        String eventJson = complianceEvents.poll(3, TimeUnit.SECONDS);
        assertThat(eventJson).isNotNull();
        assertThat(eventJson).contains("ComplianceCaseCreated");
        listenerContainer.removeMessageListener(listener);
    }

    @Test
    void scheduledTransferExecutorClaimsDueSchedulesAndExecutesIdempotently() {
        User sender = createUser("tx-sched-src@digibank.test");
        User recipient = createUser("tx-sched-dst@digibank.test");
        Account src = openAndFund(sender, 200_000L);
        Account dst = openAndFund(recipient, 10_000L);
        jdbcTemplate.update("UPDATE accounts SET created_at = NOW() - INTERVAL '60 days' WHERE id = ?", src.getId());
        velocityService.recordCommittedTransfer(
                src.getId(),
                dst.getId(),
                UUID.randomUUID(),
                10_000L,
                Instant.now().minus(10, ChronoUnit.DAYS).toEpochMilli()
        );

        scheduledTransferService.create(
                sender.getId(),
                new CreateScheduledTransferRequest(
                        src.getId(),
                        dst.getId(),
                        null,
                        15_000L,
                        "USD",
                        "RENT",
                        "Monthly Rent",
                        30,
                        Instant.now().minusSeconds(60)
                )
        );

        int executed = scheduledTransferService.executeDueSchedules();
        assertThat(executed).isEqualTo(1);
        assertThat(accountRepository.findById(src.getId()).orElseThrow().getPostedBalanceMinor()).isEqualTo(185_000L);
        assertThat(accountRepository.findById(dst.getId()).orElseThrow().getPostedBalanceMinor()).isEqualTo(25_000L);

        // Second immediate invocation finds no due schedules
        assertThat(scheduledTransferService.executeDueSchedules()).isZero();
    }

    private User createUser(String email) {
        return userRepository.save(new User(
                UUID.randomUUID(),
                email,
                passwordEncoder.encode("StrongPass123!"),
                "Transfer Test User",
                UserRole.CUSTOMER
        ));
    }

    private Account openAndFund(User user, long amountMinor) {
        UUID accountId = accountService.openCustomerAccount(
                user.getId(),
                new OpenAccountRequest(AccountType.CHECKING, "USD"),
                "127.0.0.1"
        ).id();
        accountService.deposit(
                user.getId(),
                "CUSTOMER",
                new CashMovementRequest(accountId, amountMinor, "USD", "Seed"),
                "127.0.0.1"
        );
        return accountRepository.findById(accountId).orElseThrow();
    }
}
