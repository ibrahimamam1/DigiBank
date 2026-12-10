package com.digibank.risk;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.digibank.accounts.domain.CardStatus;
import com.digibank.accounts.service.AccountService;
import com.digibank.accounts.service.VirtualCardService;
import com.digibank.accounts.web.AccountDtos.CashMovementRequest;
import com.digibank.accounts.web.AccountDtos.IssueCardRequest;
import com.digibank.accounts.web.AccountDtos.OpenAccountRequest;
import com.digibank.accounts.web.AccountDtos.UpdateCardControlsRequest;
import com.digibank.accounts.web.AccountDtos.VirtualCardResponse;
import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.repository.UserRepository;
import com.digibank.identity.security.JwtService;
import com.digibank.ledger.domain.AccountType;
import com.digibank.risk.domain.InferenceEngineType;
import com.digibank.risk.domain.RiskBand;
import com.digibank.risk.repository.RiskAssessmentRepository;
import com.digibank.risk.service.OnnxFraudScorer;
import com.digibank.risk.service.RiskScoringService;
import com.digibank.risk.service.RiskScoringService.RiskEvaluationResult;
import com.digibank.risk.service.RiskScoringService.TransferRiskInput;
import com.digibank.risk.service.VelocityService;
import com.digibank.risk.service.VelocityService.VelocitySnapshot;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.web.server.ResponseStatusException;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class RiskScoringIntegrationTest {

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
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private CorrelationIdFilter correlationIdFilter;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

    @Autowired
    private AccountService accountService;

    @Autowired
    private VirtualCardService virtualCardService;

    @Autowired
    private VelocityService velocityService;

    @Autowired
    private OnnxFraudScorer onnxScorer;

    @Autowired
    private RiskScoringService riskScoringService;

    @Autowired
    private RiskAssessmentRepository riskAssessmentRepository;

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
    void onnxInferenceMeetsSub20MsP99LatencyAndSeparatesLowVsHighRisk() {
        assertThat(onnxScorer.isHealthy()).isTrue();
        assertThat(onnxScorer.getManifest().featureNames()).hasSize(16);

        User sender = createUser("ml-sender@digibank.test", UserRole.CUSTOMER);
        User recipientKnown = createUser("ml-known@digibank.test", UserRole.CUSTOMER);
        User recipientNew = createUser("ml-new@digibank.test", UserRole.CUSTOMER);

        UUID srcId = openAndFund(sender, 1_000_000L);
        UUID knownId = openAndFund(recipientKnown, 50_000L);
        UUID newId = openAndFund(recipientNew, 10_000L);

        // Age the account to 30 days for realistic baseline behavior
        jdbcTemplate.update("UPDATE accounts SET created_at = NOW() - INTERVAL '30 days' WHERE id = ?", srcId);

        // Record prior known beneficiary relationship
        Instant now = Instant.now();
        velocityService.recordCommittedTransfer(
                srcId,
                knownId,
                UUID.randomUUID(),
                12_000L,
                now.minus(3, ChronoUnit.DAYS).toEpochMilli()
        );

        // Daytime normal transfer to known beneficiary -> LOW risk
        Instant daytime = Instant.parse("2026-12-10T14:00:00Z");
        RiskEvaluationResult lowResult = riskScoringService.evaluateAndPersist(new TransferRiskInput(
                UUID.randomUUID(),
                srcId,
                knownId,
                8_500L,
                "USD",
                daytime,
                false,
                false,
                false,
                false
        ));
        assertThat(lowResult.engine()).isEqualTo(InferenceEngineType.ONNX_RUNTIME);
        assertThat(lowResult.decisionBand()).isEqualTo(RiskBand.LOW);
        assertThat(lowResult.riskScore()).isLessThan(0.35);

        // Simulate ATO burst + new beneficiary + nocturnal + device/IP mismatch + high balance drain -> HIGH risk
        for (int i = 0; i < 4; i++) {
            velocityService.recordCommittedTransfer(
                    srcId,
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    180_000L,
                    daytime.minus(i + 1L, ChronoUnit.MINUTES).toEpochMilli()
            );
        }
        Instant nocturnal = Instant.parse("2026-12-10T02:30:00Z");
        RiskEvaluationResult highResult = riskScoringService.evaluateAndPersist(new TransferRiskInput(
                UUID.randomUUID(),
                srcId,
                newId,
                880_000L,
                "USD",
                nocturnal,
                true,
                false,
                false,
                false
        ));
        assertThat(highResult.engine()).isEqualTo(InferenceEngineType.ONNX_RUNTIME);
        assertThat(highResult.decisionBand()).isEqualTo(RiskBand.HIGH);
        assertThat(highResult.riskScore()).isGreaterThanOrEqualTo(0.75);
        assertThat(highResult.reasonCodes()).isNotEmpty();

        // Benchmark 200 sequential ONNX inferences to verify sub-20ms p99
        List<Long> latenciesMicros = new ArrayList<>(200);
        float[] sampleVector = new float[16];
        sampleVector[0] = 250.0f;
        sampleVector[1] = (float) Math.log1p(250.0);
        sampleVector[2] = 1.2f;
        sampleVector[12] = 720.0f;
        for (int i = 0; i < 200; i++) {
            latenciesMicros.add(assertDoesNotThrowScore(sampleVector));
        }
        Collections.sort(latenciesMicros);
        long p99Micros = latenciesMicros.get(197);
        assertThat(p99Micros).isLessThan(20_000L);
    }

    @Test
    void redisLuaVelocityTracksWindowsAndPrunesExpiredEntries() {
        UUID src = UUID.randomUUID();
        UUID beneA = UUID.randomUUID();
        UUID beneB = UUID.randomUUID();
        long nowMs = System.currentTimeMillis();

        // 25h ago -> must be pruned from 24h window
        velocityService.recordCommittedTransfer(src, beneA, UUID.randomUUID(), 5_000L, nowMs - 90_000_000L);
        // 2h ago -> inside 24h, outside 1h and 10m
        velocityService.recordCommittedTransfer(src, beneA, UUID.randomUUID(), 10_000L, nowMs - 7_200_000L);
        // 3m ago and 1m ago -> inside 10m, 1h, and 24h
        velocityService.recordCommittedTransfer(src, beneA, UUID.randomUUID(), 20_000L, nowMs - 180_000L);
        velocityService.recordCommittedTransfer(src, beneA, UUID.randomUUID(), 30_000L, nowMs - 60_000L);

        VelocitySnapshot snapKnown = velocityService.readVelocity(src, beneA, nowMs);
        assertThat(snapKnown.redisAvailable()).isTrue();
        assertThat(snapKnown.txCount10m()).isEqualTo(2L);
        assertThat(snapKnown.txCount1h()).isEqualTo(2L);
        assertThat(snapKnown.txCount24h()).isEqualTo(3L);
        assertThat(snapKnown.outflow10mMinor()).isEqualTo(50_000L);
        assertThat(snapKnown.outflow24hMinor()).isEqualTo(60_000L);
        assertThat(snapKnown.newBeneficiary()).isFalse();
        assertThat(snapKnown.beneficiaryFanIn24h()).isEqualTo(1L);

        VelocitySnapshot snapNew = velocityService.readVelocity(src, beneB, nowMs);
        assertThat(snapNew.newBeneficiary()).isTrue();
        assertThat(snapNew.beneficiaryFanIn24h()).isZero();
    }

    @Test
    void hardRulesAndOnnxFailSafeFallbackEngageDeterministically() {
        User sender = createUser("fallback-src@digibank.test", UserRole.CUSTOMER);
        User recipient = createUser("fallback-dst@digibank.test", UserRole.CUSTOMER);
        UUID srcId = openAndFund(sender, 800_000L);
        UUID dstId = openAndFund(recipient, 10_000L);

        // Frozen card blocks card-channel transfer via hard rule before ML scoring
        VirtualCardResponse card = virtualCardService.issueCard(
                sender.getId(),
                new IssueCardRequest(srcId, 100_000L),
                "127.0.0.1"
        );
        virtualCardService.updateControls(
                sender.getId(),
                card.id(),
                new UpdateCardControlsRequest(0L, CardStatus.FROZEN, 100_000L, true, false),
                "127.0.0.1"
        );

        assertThatThrownBy(() -> riskScoringService.evaluateAndPersist(new TransferRiskInput(
                UUID.randomUUID(),
                srcId,
                dstId,
                25_000L,
                "USD",
                Instant.now(),
                false,
                true,
                true,
                false
        )))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("frozen");

        // Force ONNX failure -> deterministic conservative rule fallback
        onnxScorer.setForceFailureForTesting(true);
        try {
            RiskEvaluationResult fallbackHigh = riskScoringService.evaluateAndPersist(new TransferRiskInput(
                    UUID.randomUUID(),
                    srcId,
                    dstId,
                    600_000L,
                    "USD",
                    Instant.now(),
                    false,
                    false,
                    false,
                    false
            ));
            assertThat(fallbackHigh.engine()).isEqualTo(InferenceEngineType.RULE_FALLBACK);
            assertThat(fallbackHigh.decisionBand()).isEqualTo(RiskBand.HIGH);
        } finally {
            onnxScorer.setForceFailureForTesting(false);
        }
        assertThat(riskAssessmentRepository.findTop500ByOrderByCreatedAtDesc()).isNotEmpty();
    }

    @Test
    void adminThresholdUpdateAndComplianceRiskSummaryWorkWithPsi() throws Exception {
        User admin = createUser("risk-admin@digibank.test", UserRole.ADMIN);
        User officer = createUser("risk-officer@digibank.test", UserRole.COMPLIANCE_OFFICER);
        String adminToken = jwtService.issueAccessToken(admin);
        String officerToken = jwtService.issueAccessToken(officer);

        mockMvc.perform(put("/api/v1/admin/risk/thresholds")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mediumThreshold\":0.40,\"highThreshold\":0.80}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(put("/api/v1/admin/risk/thresholds")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + adminToken)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mediumThreshold\":0.40,\"highThreshold\":0.80}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ruleVersion").value(2))
                .andExpect(jsonPath("$.mediumThreshold").value(0.40))
                .andExpect(jsonPath("$.highThreshold").value(0.80));

        mockMvc.perform(get("/api/v1/compliance/risk/summary")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.onnxHealthy").value(true))
                .andExpect(jsonPath("$.modelVersion").value("fraud-lgbm-v1"))
                .andExpect(jsonPath("$.activeRule.ruleVersion").value(2))
                .andExpect(jsonPath("$.psi.status").isNotEmpty());
    }

    private long assertDoesNotThrowScore(float[] vector) {
        try {
            return onnxScorer.score(vector).latencyMicros();
        } catch (Exception ex) {
            throw new AssertionError(ex);
        }
    }

    private User createUser(String email, UserRole role) {
        return userRepository.save(new User(
                UUID.randomUUID(),
                email,
                passwordEncoder.encode("StrongPass123!"),
                "Risk Test User",
                role
        ));
    }

    private UUID openAndFund(User user, long amountMinor) {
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
        return accountId;
    }
}
