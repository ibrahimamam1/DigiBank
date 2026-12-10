package com.digibank.transfers.web;

import com.digibank.common.config.SecurityProperties;
import com.digibank.common.ratelimit.RedisRateLimitService;
import com.digibank.identity.security.AuthenticatedUser;
import com.digibank.ledger.service.IdempotencyService.IdempotentResult;
import com.digibank.transfers.service.TransferService;
import com.digibank.transfers.web.TransferDtos.CreateTransferRequest;
import com.digibank.transfers.web.TransferDtos.TransferResponse;
import com.digibank.transfers.web.TransferDtos.VerifyMfaRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer money transfer and step-up MFA endpoints.
 */
@RestController
@RequestMapping("/api/v1/transfers")
public class TransferController {

    private final TransferService transferService;
    private final RedisRateLimitService rateLimitService;
    private final SecurityProperties securityProperties;

    public TransferController(
            TransferService transferService,
            RedisRateLimitService rateLimitService,
            SecurityProperties securityProperties
    ) {
        this.transferService = transferService;
        this.rateLimitService = rateLimitService;
        this.securityProperties = securityProperties;
    }

    @GetMapping
    public List<TransferResponse> listTransfers(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestParam(defaultValue = "25") int limit
    ) {
        return transferService.listCustomerTransfers(user.getUserId(), limit);
    }

    @PostMapping
    public ResponseEntity<TransferResponse> createTransfer(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CreateTransferRequest request,
            HttpServletRequest httpRequest
    ) {
        rateLimitService.checkLimit(
                "transfers:submit:" + user.getUserId(),
                securityProperties.rateLimit().transfersMaxPerMinute(),
                60
        );
        IdempotentResult<TransferResponse> result = transferService.initiateTransfer(
                user.getUserId(),
                user.getRole().name(),
                "POST:/api/v1/transfers",
                idempotencyKey,
                request,
                extractIp(httpRequest)
        );
        return ResponseEntity.status(result.httpStatus())
                .header("Idempotency-Replayed", String.valueOf(result.replayed()))
                .body(result.body());
    }

    @PostMapping("/{transferId}/mfa/verify")
    public TransferResponse verifyMfa(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID transferId,
            @Valid @RequestBody VerifyMfaRequest request,
            HttpServletRequest httpRequest
    ) {
        return transferService.verifyStepUpMfa(
                user.getUserId(),
                transferId,
                request.otpCode(),
                extractIp(httpRequest)
        );
    }

    private static String extractIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
