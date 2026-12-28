package com.digibank.accounts.web;

import com.digibank.accounts.service.AccountService;
import com.digibank.accounts.web.AccountDtos.AccountSummaryResponse;
import com.digibank.accounts.web.AccountDtos.CashMovementRequest;
import com.digibank.accounts.web.AccountDtos.CashMovementResponse;
import com.digibank.accounts.web.AccountDtos.LedgerPageResponse;
import com.digibank.accounts.web.AccountDtos.OpenAccountRequest;
import com.digibank.identity.security.AuthenticatedUser;
import com.digibank.ledger.service.IdempotencyService;
import com.digibank.ledger.service.IdempotencyService.IdempotentResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer endpoints for accounts, idempotent deposits/withdrawals, and cursor-paginated ledger history.
 */
@RestController
@RequestMapping("/api/v1")
public class AccountController {

    private final AccountService accountService;
    private final IdempotencyService idempotencyService;

    public AccountController(AccountService accountService, IdempotencyService idempotencyService) {
        this.accountService = accountService;
        this.idempotencyService = idempotencyService;
    }

    @GetMapping("/accounts")
    public List<AccountSummaryResponse> listAccounts(@AuthenticationPrincipal AuthenticatedUser user) {
        return accountService.listCustomerAccounts(user.getUserId());
    }

    @PostMapping("/accounts")
    public ResponseEntity<AccountSummaryResponse> openAccount(
            @AuthenticationPrincipal AuthenticatedUser user,
            @Valid @RequestBody OpenAccountRequest request,
            HttpServletRequest httpRequest
    ) {
        AccountSummaryResponse created = accountService.openCustomerAccount(
                user.getUserId(),
                request,
                extractIp(httpRequest)
        );
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @DeleteMapping("/accounts/{accountId}")
    public ResponseEntity<Void> closeAccount(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId,
            HttpServletRequest httpRequest
    ) {
        accountService.closeCustomerAccount(
                user.getUserId(),
                user.getRole().name(),
                accountId,
                extractIp(httpRequest)
        );
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/accounts/{accountId}/ledger")
    public LedgerPageResponse getAccountLedger(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId,
            @RequestParam(required = false) String cursor,
            @RequestParam(defaultValue = "20") int limit
    ) {
        return accountService.getLedgerPage(user.getUserId(), accountId, cursor, limit);
    }

    @PostMapping("/deposits")
    public ResponseEntity<CashMovementResponse> deposit(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CashMovementRequest request,
            HttpServletRequest httpRequest
    ) {
        IdempotentResult<CashMovementResponse> result = idempotencyService.execute(
                user.getUserId(),
                "POST:/api/v1/deposits",
                idempotencyKey,
                request,
                HttpStatus.CREATED.value(),
                CashMovementResponse.class,
                () -> accountService.deposit(user.getUserId(), user.getRole().name(), request, extractIp(httpRequest))
        );
        return ResponseEntity.status(result.httpStatus())
                .header("Idempotency-Replayed", String.valueOf(result.replayed()))
                .body(result.body());
    }

    @PostMapping("/withdrawals")
    public ResponseEntity<CashMovementResponse> withdraw(
            @AuthenticationPrincipal AuthenticatedUser user,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CashMovementRequest request,
            HttpServletRequest httpRequest
    ) {
        IdempotentResult<CashMovementResponse> result = idempotencyService.execute(
                user.getUserId(),
                "POST:/api/v1/withdrawals",
                idempotencyKey,
                request,
                HttpStatus.CREATED.value(),
                CashMovementResponse.class,
                () -> accountService.withdraw(user.getUserId(), user.getRole().name(), request, extractIp(httpRequest))
        );
        return ResponseEntity.status(result.httpStatus())
                .header("Idempotency-Replayed", String.valueOf(result.replayed()))
                .body(result.body());
    }

    private static String extractIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
