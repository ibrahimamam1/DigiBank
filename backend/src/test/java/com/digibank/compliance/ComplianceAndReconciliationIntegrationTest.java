package com.digibank.compliance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.digibank.accounts.service.AccountService;
import com.digibank.accounts.web.AccountDtos.CashMovementRequest;
import com.digibank.accounts.web.AccountDtos.OpenAccountRequest;
import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.compliance.domain.ComplianceCase;
import com.digibank.compliance.domain.ComplianceCaseStatus;
import com.digibank.compliance.repository.ComplianceCaseRepository;
import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.repository.UserRepository;
import com.digibank.identity.security.JwtService;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.domain.AccountType;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.risk.service.VelocityService;
import com.digibank.transfers.domain.TransferStatus;
import com.digibank.transfers.repository.TransferRepository;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
import tools.jackson.databind.json.JsonMapper;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK)
@Testcontainers
class ComplianceAndReconciliationIntegrationTest {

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
    private ComplianceCaseRepository complianceCaseRepository;

    @Autowired
    private TransferRepository transferRepository;

    @Autowired
    private AccountService accountService;

    @Autowired
    private VelocityService velocityService;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JwtService jwtService;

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
    void analystApproveRejectConflictReversalInspectorAndReconciliationWorkEndToEnd() throws Exception {
        User sender = createUser("comp-src@digibank.test", UserRole.CUSTOMER);
        User recipient = createUser("comp-dst@digibank.test", UserRole.CUSTOMER);
        User officerA = createUser("officer-a@digibank.test", UserRole.COMPLIANCE_OFFICER);
        User officerB = createUser("officer-b@digibank.test", UserRole.COMPLIANCE_OFFICER);

        String senderToken = jwtService.issueAccessToken(sender);
        String officerAToken = jwtService.issueAccessToken(officerA);
        String officerBToken = jwtService.issueAccessToken(officerB);

        Account src = openAndFund(sender, 2_000_000L);
        Account dst = openAndFund(recipient, 50_000L);

        // Trigger high-risk burst velocity so transfers enter HELD_FOR_REVIEW
        long nowMs = System.currentTimeMillis();
        for (int i = 0; i < 4; i++) {
            velocityService.recordCommittedTransfer(
                    src.getId(),
                    UUID.randomUUID(),
                    UUID.randomUUID(),
                    200_000L,
                    nowMs - (i + 1L) * 60_000L
            );
        }

        UUID transfer1 = createHighRiskTransfer(senderToken, src.getId(), dst.getId(), 850_000L);
        ComplianceCase case1 = complianceCaseRepository.findByTransferId(transfer1).orElseThrow();

        // Officer A inspects case details
        mockMvc.perform(get("/api/v1/compliance/cases/" + case1.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("OPEN"))
                .andExpect(jsonPath("$.reasonCodes").isNotEmpty());

        // Officer A approves case1 -> settles hold and posts ledger entry
        mockMvc.perform(post("/api/v1/compliance/cases/" + case1.getId() + "/decision")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerAToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"verdict":"APPROVED","rationale":"Verified customer via callback"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.transferStatus").value("POSTED"));

        assertThat(accountRepository.findById(src.getId()).orElseThrow().getPostedBalanceMinor())
                .isEqualTo(1_150_000L);
        assertThat(accountRepository.findById(dst.getId()).orElseThrow().getPostedBalanceMinor())
                .isEqualTo(900_000L);

        // Officer B concurrently attempts to reject with stale version=0 -> 409 Conflict
        mockMvc.perform(post("/api/v1/compliance/cases/" + case1.getId() + "/decision")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerBToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"verdict":"REJECTED","rationale":"Conflicting decision"}
                                """))
                .andExpect(status().isConflict());

        // Second high-risk transfer -> Officer B rejects, restoring available balance
        UUID transfer2 = createHighRiskTransfer(senderToken, src.getId(), dst.getId(), 600_000L);
        ComplianceCase case2 = complianceCaseRepository.findByTransferId(transfer2).orElseThrow();
        assertThat(accountRepository.findById(src.getId()).orElseThrow().getAvailableBalanceMinor())
                .isEqualTo(550_000L);

        mockMvc.perform(post("/api/v1/compliance/cases/" + case2.getId() + "/decision")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerBToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"version":0,"verdict":"REJECTED","rationale":"Confirmed unauthorized device"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("REJECTED"))
                .andExpect(jsonPath("$.transferStatus").value("REJECTED"));

        assertThat(accountRepository.findById(src.getId()).orElseThrow().getAvailableBalanceMinor())
                .isEqualTo(1_150_000L);
        assertThat(complianceCaseRepository.findById(case2.getId()).orElseThrow().getStatus())
                .isEqualTo(ComplianceCaseStatus.REJECTED);

        // Post-settlement compensating reversal of transfer1
        mockMvc.perform(post("/api/v1/compliance/transfers/" + transfer1 + "/reverse")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerAToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rationale\":\"Confirmed account takeover post-settlement\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.referenceType").value("REVERSAL"))
                .andExpect(jsonPath("$.reversesEntryId").isNotEmpty());

        assertThat(transferRepository.findById(transfer1).orElseThrow().getStatus())
                .isEqualTo(TransferStatus.REVERSED);
        assertThat(accountRepository.findById(src.getId()).orElseThrow().getPostedBalanceMinor())
                .isEqualTo(2_000_000L);
        assertThat(accountRepository.findById(dst.getId()).orElseThrow().getPostedBalanceMinor())
                .isEqualTo(50_000L);

        // Re-reversing an already reversed transfer is rejected with 409 Conflict
        mockMvc.perform(post("/api/v1/compliance/transfers/" + transfer1 + "/reverse")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerAToken)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"rationale\":\"Duplicate reversal attempt\"}"))
                .andExpect(status().isConflict());

        // Ledger Inspector search by transfer1 returns both original and reversal journals
        mockMvc.perform(get("/api/v1/compliance/ledger/search?q=" + transfer1)
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));

        // Three-tier automated reconciliation verifies zero discrepancies across the entire ledger
        mockMvc.perform(post("/api/v1/compliance/reconciliation/run")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerAToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("HEALTHY"))
                .andExpect(jsonPath("$.unbalancedJournalsCount").value(0))
                .andExpect(jsonPath("$.currencyImbalanceCount").value(0))
                .andExpect(jsonPath("$.accountBalanceMismatches").value(0));
    }

    private UUID createHighRiskTransfer(String token, UUID srcId, UUID dstId, long amountMinor) throws Exception {
        MvcResult res = mockMvc.perform(post("/api/v1/transfers")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
                        .header("Idempotency-Key", UUID.randomUUID().toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "sourceAccountId": "%s",
                                  "recipientAccountId": "%s",
                                  "amountMinor": %d,
                                  "currency": "USD",
                                  "description": "High risk wire",
                                  "deviceIpMismatch": true
                                }
                                """.formatted(srcId, dstId, amountMinor)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("HELD_FOR_REVIEW"))
                .andReturn();
        return UUID.fromString(jsonMapper.readTree(res.getResponse().getContentAsString()).get("id").asString());
    }

    private User createUser(String email, UserRole role) {
        return userRepository.save(new User(
                UUID.randomUUID(),
                email,
                passwordEncoder.encode("StrongPass123!"),
                "Compliance Test User",
                role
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
