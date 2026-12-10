package com.digibank.demo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.compliance.domain.ComplianceCaseStatus;
import com.digibank.compliance.repository.ComplianceCaseRepository;
import com.digibank.ledger.repository.AccountRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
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
class DemoAndObservabilityIntegrationTest {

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
        registry.add("app.demo.seed-on-startup", () -> "true");
        registry.add("app.demo.enabled", () -> "true");
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private CorrelationIdFilter correlationIdFilter;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private ComplianceCaseRepository complianceCaseRepository;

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
    void demoSeederSimulatorAndPrometheusMetricsWorkEndToEnd() throws Exception {
        var aliceChecking = accountRepository.findByAccountNumber("CHK-DEMO-1001").orElseThrow();
        assertThat(complianceCaseRepository.findTop100ByStatusOrderByCreatedAtDesc(ComplianceCaseStatus.OPEN))
                .hasSizeGreaterThanOrEqualTo(4);

        // Switch role to Alice (CUSTOMER)
        MvcResult aliceLogin = mockMvc.perform(post("/api/v1/demo/switch-role")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"CUSTOMER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.email").value("alice@digibank.demo"))
                .andReturn();
        String aliceToken = jsonMapper.readTree(aliceLogin.getResponse().getContentAsString())
                .get("accessToken").asString();

        // Analytics pre-seeded for Alice
        mockMvc.perform(get("/api/v1/analytics/accounts/" + aliceChecking.getId())
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + aliceToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.recurringBills.length()").value(2))
                .andExpect(jsonPath("$.anomalies.length()").value(2));

        // Trigger NORMAL_TRANSFER, MEDIUM_MFA, HIGH_HOLD, and CONCURRENT_BURST
        mockMvc.perform(post("/api/v1/demo/trigger")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"NORMAL_TRANSFER\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transfer.status").value("POSTED"));

        mockMvc.perform(post("/api/v1/demo/trigger")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"MEDIUM_MFA\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transfer.status").value("AWAITING_MFA"))
                .andExpect(jsonPath("$.transfer.demoOtpCode").isNotEmpty());

        mockMvc.perform(post("/api/v1/demo/trigger")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"HIGH_HOLD\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transfer.status").value("HELD_FOR_REVIEW"));

        mockMvc.perform(post("/api/v1/demo/trigger")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"scenario\":\"CONCURRENT_BURST\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRequests").value(20))
                .andExpect(jsonPath("$.rejectedOrFailed").value(0));

        // Prometheus metrics endpoint exposes custom financial & ONNX timers/counters
        MvcResult promRes = mockMvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn();
        String promBody = promRes.getResponse().getContentAsString();
        assertThat(promBody).contains("digibank_transfers_total");
        assertThat(promBody).contains("digibank_onnx_inference_duration_seconds");
        assertThat(promBody).contains("digibank_transfers_db_lock_settlement_duration_seconds");
        assertThat(promBody).contains("digibank_reconciliation_discrepancies");
    }
}
