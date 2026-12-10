package com.digibank.demo;

import com.digibank.identity.domain.User;
import com.digibank.identity.domain.UserRole;
import com.digibank.identity.repository.UserRepository;
import com.digibank.identity.security.CookieService;
import com.digibank.identity.service.AuthService;
import com.digibank.identity.service.AuthService.IssuedSession;
import com.digibank.identity.web.AuthDtos.AuthResponse;
import com.digibank.ledger.domain.Account;
import com.digibank.ledger.repository.AccountRepository;
import com.digibank.risk.service.RiskScoringService;
import com.digibank.risk.service.VelocityService;
import com.digibank.transfers.service.TransferService;
import com.digibank.transfers.web.TransferDtos.CreateTransferRequest;
import com.digibank.transfers.web.TransferDtos.TransferResponse;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Recruiter demo and live traffic simulation endpoints (enabled via {@code app.demo.enabled=true}).
 */
@RestController
@RequestMapping("/api/v1/demo")
@ConditionalOnProperty(name = "app.demo.enabled", havingValue = "true", matchIfMissing = true)
public class DemoController {

    public enum DemoScenario {
        NORMAL_TRANSFER,
        MEDIUM_MFA,
        HIGH_HOLD,
        CONCURRENT_BURST
    }

    public record SwitchRoleRequest(@NotNull UserRole role) {
    }

    public record TriggerRequest(@NotNull DemoScenario scenario) {
    }

    private final AuthService authService;
    private final CookieService cookieService;
    private final UserRepository userRepository;
    private final AccountRepository accountRepository;
    private final TransferService transferService;
    private final VelocityService velocityService;
    private final RiskScoringService riskScoringService;

    public DemoController(
            AuthService authService,
            CookieService cookieService,
            UserRepository userRepository,
            AccountRepository accountRepository,
            TransferService transferService,
            VelocityService velocityService,
            RiskScoringService riskScoringService
    ) {
        this.authService = authService;
        this.cookieService = cookieService;
        this.userRepository = userRepository;
        this.accountRepository = accountRepository;
        this.transferService = transferService;
        this.velocityService = velocityService;
        this.riskScoringService = riskScoringService;
    }

    @GetMapping("/context")
    public Map<String, Object> context() {
        Account aliceChecking = accountRepository.findByAccountNumber("CHK-DEMO-1001").orElse(null);
        return Map.of(
                "demoEnabled", true,
                "aliceEmail", DemoDataSeeder.ALICE_EMAIL,
                "officerEmail", DemoDataSeeder.OFFICER_EMAIL,
                "aliceCheckingId", aliceChecking != null ? aliceChecking.getId().toString() : "",
                "aliceCheckingNumber", "CHK-DEMO-1001",
                "bobCheckingNumber", "CHK-DEMO-3001",
                "muleCheckingNumber", "CHK-MULE-9001"
        );
    }

    @PostMapping("/switch-role")
    public ResponseEntity<AuthResponse> switchRole(
            @Valid @RequestBody SwitchRoleRequest request,
            HttpServletRequest httpRequest
    ) {
        String email = switch (request.role()) {
            case CUSTOMER -> DemoDataSeeder.ALICE_EMAIL;
            case COMPLIANCE_OFFICER -> DemoDataSeeder.OFFICER_EMAIL;
            case ADMIN -> DemoDataSeeder.ADMIN_EMAIL;
        };
        IssuedSession session = authService.issueDemoSession(email, httpRequest.getRemoteAddr());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, cookieService.buildRefreshCookie(session.rawRefreshToken()).toString())
                .body(session.response());
    }

    @PostMapping("/trigger")
    public Map<String, Object> triggerScenario(
            @Valid @RequestBody TriggerRequest request,
            HttpServletRequest httpRequest
    ) throws Exception {
        User alice = userRepository.findByEmailIgnoreCase(DemoDataSeeder.ALICE_EMAIL)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Demo user not seeded"));
        Account aliceChecking = accountRepository.findByAccountNumber("CHK-DEMO-1001")
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Demo checking not found"));
        Account bobChecking = accountRepository.findByAccountNumber("CHK-DEMO-3001")
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Bob checking not found"));
        Account muleChecking = accountRepository.findByAccountNumber("CHK-MULE-9001")
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Mule checking not found"));

        String ip = httpRequest.getRemoteAddr();

        return switch (request.scenario()) {
            case NORMAL_TRANSFER -> {
                TransferResponse tx = transferService.initiateTransfer(
                        alice.getId(),
                        UserRole.CUSTOMER.name(),
                        "POST:/api/v1/transfers",
                        UUID.randomUUID().toString(),
                        new CreateTransferRequest(
                                aliceChecking.getId(),
                                bobChecking.getId(),
                                null,
                                4_500L,
                                "USD",
                                "DINING",
                                "Demo Normal Coffee Split",
                                false,
                                false,
                                false,
                                false
                        ),
                        ip
                ).body();
                yield Map.of("scenario", "NORMAL_TRANSFER", "transfer", tx);
            }
            case MEDIUM_MFA -> {
                // Temporarily widen medium band only if score is slightly below 0.35 so demo MFA always triggers
                var currentRule = riskScoringService.getActiveRule();
                riskScoringService.updateThresholds(alice.getId(), 0.000001, 0.98);
                try {
                    TransferResponse tx = transferService.initiateTransfer(
                            alice.getId(),
                            UserRole.CUSTOMER.name(),
                            "POST:/api/v1/transfers",
                            UUID.randomUUID().toString(),
                            new CreateTransferRequest(
                                    aliceChecking.getId(),
                                    bobChecking.getId(),
                                    null,
                                    95_000L,
                                    "USD",
                                    "TRANSFER",
                                    "Demo Medium-Risk Step-Up Challenge",
                                    true,
                                    false,
                                    false,
                                    false
                            ),
                            ip
                    ).body();
                    yield Map.of("scenario", "MEDIUM_MFA", "transfer", tx);
                } finally {
                    riskScoringService.updateThresholds(
                            alice.getId(),
                            currentRule.getMediumThreshold(),
                            currentRule.getHighThreshold()
                    );
                }
            }
            case HIGH_HOLD -> {
                long nowMs = System.currentTimeMillis();
                for (int i = 0; i < 4; i++) {
                    velocityService.recordCommittedTransfer(
                            aliceChecking.getId(),
                            UUID.randomUUID(),
                            UUID.randomUUID(),
                            150_000L,
                            nowMs - (i + 1L) * 45_000L
                    );
                }
                long holdAmount = Math.min(250_000L, Math.max(50_000L, aliceChecking.getAvailableBalanceMinor() / 2));
                TransferResponse tx = transferService.initiateTransfer(
                        alice.getId(),
                        UserRole.CUSTOMER.name(),
                        "POST:/api/v1/transfers",
                        UUID.randomUUID().toString(),
                        new CreateTransferRequest(
                                aliceChecking.getId(),
                                muleChecking.getId(),
                                null,
                                holdAmount,
                                "USD",
                                "TRANSFER",
                                "Demo High-Risk Anomaly Wire",
                                true,
                                false,
                                false,
                                false
                        ),
                        ip
                ).body();
                yield Map.of("scenario", "HIGH_HOLD", "transfer", tx);
            }
            case CONCURRENT_BURST -> runConcurrentBurst(alice.getId(), aliceChecking.getId(), bobChecking.getId(), ip);
        };
    }

    private Map<String, Object> runConcurrentBurst(UUID userId, UUID srcId, UUID dstId, String ip) throws Exception {
        int totalRequests = 20;
        long startNs = System.nanoTime();
        ExecutorService pool = Executors.newVirtualThreadPerTaskExecutor();
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger posted = new AtomicInteger();
        AtomicInteger mfa = new AtomicInteger();
        AtomicInteger held = new AtomicInteger();
        AtomicInteger failed = new AtomicInteger();
        List<Future<Void>> futures = new ArrayList<>(totalRequests);

        for (int i = 0; i < totalRequests; i++) {
            final int idx = i;
            futures.add(pool.submit((Callable<Void>) () -> {
                gate.await();
                try {
                    TransferResponse res = transferService.initiateTransfer(
                            userId,
                            UserRole.CUSTOMER.name(),
                            "POST:/api/v1/transfers",
                            UUID.randomUUID().toString(),
                            new CreateTransferRequest(
                                    srcId,
                                    dstId,
                                    null,
                                    1_500L,
                                    "USD",
                                    "TRANSFER",
                                    "Burst transfer #" + idx,
                                    false,
                                    false,
                                    false,
                                    false
                            ),
                            ip
                    ).body();
                    switch (res.status()) {
                        case POSTED -> posted.incrementAndGet();
                        case AWAITING_MFA -> mfa.incrementAndGet();
                        case HELD_FOR_REVIEW -> held.incrementAndGet();
                        default -> failed.incrementAndGet();
                    }
                } catch (RuntimeException ex) {
                    failed.incrementAndGet();
                }
                return null;
            }));
        }

        gate.countDown();
        for (Future<Void> f : futures) {
            f.get();
        }
        pool.close();
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        Account updated = accountRepository.findById(srcId).orElseThrow();

        return Map.of(
                "scenario", "CONCURRENT_BURST",
                "totalRequests", totalRequests,
                "posted", posted.get(),
                "awaitingMfa", mfa.get(),
                "heldForReview", held.get(),
                "rejectedOrFailed", failed.get(),
                "elapsedMs", elapsedMs,
                "aliceAvailableBalanceMinor", updated.getAvailableBalanceMinor()
        );
    }
}
