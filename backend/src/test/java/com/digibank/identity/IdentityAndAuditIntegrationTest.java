package com.digibank.identity;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.digibank.audit.repository.AuditLogRepository;
import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.repository.RefreshTokenRepository;
import com.digibank.identity.repository.UserRepository;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
class IdentityAndAuditIntegrationTest {

    private static final Pattern COOKIE_VALUE_PATTERN = Pattern.compile("digibank_refresh=([^;]+)");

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
        registry.add("app.security.rate-limit.login-max-per-minute", () -> "50");
        registry.add("app.security.rate-limit.register-max-per-minute", () -> "4");
        registry.add("app.security.rate-limit.refresh-max-per-minute", () -> "50");
        registry.add("app.demo.seed-on-startup", () -> "false");
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JsonMapper jsonMapper;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private RefreshTokenRepository refreshTokenRepository;

    @Autowired
    private AuditLogRepository auditLogRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private CorrelationIdFilter correlationIdFilter;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(correlationIdFilter)
                .apply(springSecurity())
                .build();
        refreshTokenRepository.deleteAll();
        userRepository.deleteAll();
    }

    @Test
    void registerLoginRefreshAndReuseDetectionRevokesEntireFamily() throws Exception {
        String registerPayload = """
                {
                  "email": "alice@digibank.test",
                  "password": "StrongPassword!1",
                  "fullName": "Alice Ledger"
                }
                """;

        MvcResult regResult = mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Correlation-Id", "corr-reg-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(registerPayload))
                .andExpect(status().isCreated())
                .andExpect(header().string("X-Correlation-Id", "corr-reg-1"))
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andExpect(jsonPath("$.user.role").value("CUSTOMER"))
                .andReturn();

        String cookie1 = extractRefreshCookieValue(regResult.getResponse().getHeader(HttpHeaders.SET_COOKIE));
        JsonNode regJson = jsonMapper.readTree(regResult.getResponse().getContentAsString());
        String accessToken = regJson.get("accessToken").asString();

        mockMvc.perform(get("/api/v1/auth/me")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + accessToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.email").value("alice@digibank.test"));

        // Rotate refresh token once -> yields cookie2
        MvcResult refreshResult = mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie("digibank_refresh", cookie1)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").isNotEmpty())
                .andReturn();

        String cookie2 = extractRefreshCookieValue(refreshResult.getResponse().getHeader(HttpHeaders.SET_COOKIE));
        assertThat(cookie2).isNotEqualTo(cookie1);

        // Replay old cookie1 -> triggers reuse detection and revokes entire family
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie("digibank_refresh", cookie1)))
                .andExpect(status().isUnauthorized());

        // Even the newer cookie2 in the compromised family is now revoked
        mockMvc.perform(post("/api/v1/auth/refresh")
                        .cookie(new Cookie("digibank_refresh", cookie2)))
                .andExpect(status().isUnauthorized());

        assertThat(auditLogRepository.findAll())
                .anyMatch(log -> "REFRESH_TOKEN_REUSE_DETECTED".equals(log.getActionType()));
    }

    @Test
    void rbacBlocksCustomerFromComplianceEndpointAndAllowsOfficer() throws Exception {
        User customer = new User(
                UUID.randomUUID(),
                "cust@digibank.test",
                passwordEncoder.encode("Password123!"),
                "Customer One",
                UserRole.CUSTOMER
        );
        User officer = new User(
                UUID.randomUUID(),
                "officer@digibank.test",
                passwordEncoder.encode("Password123!"),
                "Compliance Officer",
                UserRole.COMPLIANCE_OFFICER
        );
        userRepository.save(customer);
        userRepository.save(officer);

        String customerToken = loginAndGetAccessToken("cust@digibank.test", "Password123!");
        String officerToken = loginAndGetAccessToken("officer@digibank.test", "Password123!");

        mockMvc.perform(get("/api/v1/compliance/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + customerToken))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/v1/compliance/status")
                        .header(HttpHeaders.AUTHORIZATION, "Bearer " + officerToken))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.portal").value("COMPLIANCE_WORKBENCH"))
                .andExpect(jsonPath("$.role").value("COMPLIANCE_OFFICER"));
    }

    @Test
    void redisRateLimiterBlocksExcessiveRegistrations() throws Exception {
        for (int i = 0; i < 4; i++) {
            String payload = """
                    {"email":"user%d@digibank.test","password":"Password123!","fullName":"User %d"}
                    """.formatted(i, i);
            mockMvc.perform(post("/api/v1/auth/register")
                            .header("X-Forwarded-For", "203.0.113.55")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(payload))
                    .andExpect(status().isCreated());
        }

        mockMvc.perform(post("/api/v1/auth/register")
                        .header("X-Forwarded-For", "203.0.113.55")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"user99@digibank.test\",\"password\":\"Password123!\",\"fullName\":\"Blocked\"}"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void auditLogsAreImmutableAtDatabaseTriggerLevel() {
        String id = UUID.randomUUID().toString();
        jdbcTemplate.update(
                """
                INSERT INTO audit_logs (id, correlation_id, action_type, entity_type, created_at)
                VALUES (?::uuid, 'corr-imm-1', 'TEST_EVENT', 'System', NOW())
                """,
                id
        );

        assertThatThrownBy(() -> jdbcTemplate.update(
                "UPDATE audit_logs SET action_type = 'TAMPERED' WHERE id = ?::uuid", id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");

        assertThatThrownBy(() -> jdbcTemplate.update(
                "DELETE FROM audit_logs WHERE id = ?::uuid", id))
                .isInstanceOf(DataAccessException.class)
                .hasMessageContaining("append-only");
    }

    private String loginAndGetAccessToken(String email, String password) throws Exception {
        String payload = """
                {"email":"%s","password":"%s"}
                """.formatted(email, password);
        MvcResult res = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(payload))
                .andExpect(status().isOk())
                .andReturn();
        return jsonMapper.readTree(res.getResponse().getContentAsString()).get("accessToken").asString();
    }

    private static String extractRefreshCookieValue(String setCookieHeader) {
        assertThat(setCookieHeader).isNotBlank();
        assertThat(setCookieHeader).contains("HttpOnly");
        Matcher matcher = COOKIE_VALUE_PATTERN.matcher(setCookieHeader);
        assertThat(matcher.find()).isTrue();
        return matcher.group(1);
    }
}
